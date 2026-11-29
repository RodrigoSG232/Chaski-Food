package com.chaskifood.app.feature.chat.data

import com.chaskifood.app.BuildConfig
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.chaskifood.app.feature.checkout.data.BuyerAuthenticationRequired
import com.chaskifood.app.feature.checkout.data.BuyerSessionChanged
import com.chaskifood.app.feature.checkout.data.BuyerTokenSource
import com.chaskifood.app.feature.chat.domain.*
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.http.*
import javax.inject.Inject

@Serializable internal data class ChatStatusResponse(val contractVersion: Int, val status: String, val chatId: String?,
    val riderName: String? = null, val closedReason: String? = null)
@Serializable internal data class ChatSendRequest(val clientMessageId: String, val text: String, val expectedChatId: String)
@Serializable internal data class ChatMessageDto(val messageId: String, val sequence: Long, val senderRole: String, val text: String,
    val createdAtEpochMillis: Long?)
@Serializable internal data class ChatSendResponse(val contractVersion: Int, val replayed: Boolean, val message: ChatMessageDto)
@Serializable internal data class ChatErrorDto(val error: String)

internal interface DeliveryChatApi {
    @GET("me/orders/{orderId}/chat") suspend fun status(@Header("Authorization") a: String, @Path("orderId") o: String): Response<ChatStatusResponse>
    @POST("me/orders/{orderId}/chat/messages") suspend fun send(@Header("Authorization") a: String, @Path("orderId") o: String,
        @Body b: ChatSendRequest): Response<ChatSendResponse>
}

private val json = Json { ignoreUnknownKeys = true }

internal class FirebaseDeliveryChatRepository @Inject constructor(
    private val api: DeliveryChatApi, private val tokens: BuyerTokenSource, private val sessions: CartSessionSource,
    private val firestore: FirebaseFirestore,
) : DeliveryChatRepository {
    private suspend fun <T> call(orderId: String, block: suspend (String) -> Response<*>, map: (Response<*>) -> ChatResult<T>): ChatResult<T> {
        if (!orderId.matches(Regex("[0-9a-f]{64}"))) return ChatResult.NotFound
        val session = sessions.current(); val uid = session.uid ?: return ChatResult.AccessDenied
        return try {
            withTimeoutOrNull(15_000) {
                val response = block("Bearer ${tokens.token(uid, session.generation)}")
                if (!sessions.isCurrent(session) || !tokens.isCurrent(uid, session.generation)) ChatResult.StaleSession
                else when (response.code()) {
                    200 -> map(response)
                    404 -> ChatResult.NotFound
                    401, 403 -> ChatResult.AccessDenied
                    400, 409, 429 -> ChatResult.Refused(response.errorBody()?.string()
                        ?.let { runCatching { json.decodeFromString<ChatErrorDto>(it).error }.getOrNull() } ?: "REFUSED")
                    else -> ChatResult.Unavailable
                }
            } ?: ChatResult.Unavailable
        } catch (c: CancellationException) { throw c }
        catch (_: BuyerSessionChanged) { ChatResult.StaleSession }
        catch (_: BuyerAuthenticationRequired) { ChatResult.AccessDenied }
        catch (_: Exception) { ChatResult.Unavailable }
    }

    override suspend fun availability(orderId: String) = call(orderId, { api.status(it, orderId) }) { r ->
        val b = r.body() as ChatStatusResponse
        ChatResult.Ok(when (b.status) {
            "OPEN" -> b.chatId?.let { ChatAvailability.Open(it, b.riderName) } ?: ChatAvailability.NotStarted
            "CLOSED" -> b.chatId?.let { ChatAvailability.Closed(it, b.closedReason) } ?: ChatAvailability.NotStarted
            "UNAVAILABLE" -> ChatAvailability.Unavailable
            else -> ChatAvailability.NotStarted
        })
    }

    override suspend fun send(orderId: String, chatId: String, clientMessageId: String, text: String) =
        call(orderId, { api.send(it, orderId, ChatSendRequest(clientMessageId, text.trim(), chatId)) }) { r ->
            ChatResult.Ok((r.body() as ChatSendResponse).message.toDomain())
        }

    override fun observe(chatId: String, limit: Int): Flow<ChatSnapshot> {
        val chatRef = firestore.collection("delivery_chats").document(chatId)
        val chatFlow = callbackFlow {
            val registration = chatRef.addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                if (error != null) { close(error.asChatError()); return@addSnapshotListener }
                // D3: only server-confirmed state; a cache-only snapshot is skipped.
                if (snapshot == null || snapshot.metadata.isFromCache) return@addSnapshotListener
                trySend((snapshot.getString("status") ?: "CLOSED") to snapshot.getString("closedReason"))
            }
            awaitClose { registration.remove() }
        }
        val messagesFlow = callbackFlow {
            // Last [limit]+1 messages by server sequence (deterministic order even with equal timestamps).
            val registration = chatRef.collection("messages").orderBy("sequence", Query.Direction.DESCENDING).limit(limit + 1L)
                .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
                    if (error != null) { close(error.asChatError()); return@addSnapshotListener }
                    if (snapshot == null || snapshot.metadata.isFromCache) return@addSnapshotListener
                    val docs = snapshot.documents
                    trySend(docs.take(limit).mapNotNull { d ->
                        val text = d.getString("text") ?: return@mapNotNull null
                        ChatMessage(d.id, d.getLong("sequence") ?: 0, d.getString("senderRole") == "BUYER", text,
                            d.getTimestamp("createdAt")?.toDate()?.time)
                    }.sortedBy { it.sequence } to (docs.size > limit))
                }
            awaitClose { registration.remove() }
        }
        // D3: the conversation is bound to the session that opened it; a sign-out or another account ends the stream
        // (the screen then drops every message), and the Firestore listeners are removed with it.
        val opened = sessions.current()
        return combine(chatFlow, messagesFlow, sessions.sessions) { (status, reason), (messages, older), session ->
            if (session != opened) throw IllegalStateException("SESSION_CHANGED")
            ChatSnapshot(status, reason, messages, older)
        }
    }
}

/** Rules refusal = authorization lost (distinct from a network error, which the screen treats as retryable). */
private fun FirebaseFirestoreException.asChatError(): Exception =
    if (code == FirebaseFirestoreException.Code.PERMISSION_DENIED) ChatAccessLost() else this

private fun ChatMessageDto.toDomain() = ChatMessage(messageId, sequence, senderRole == "BUYER", text, createdAtEpochMillis)

@Module @InstallIn(SingletonComponent::class)
internal abstract class ChatDataModule {
    @Binds abstract fun bindRepository(impl: FirebaseDeliveryChatRepository): DeliveryChatRepository
    companion object {
        @Provides fun provideApi(retrofit: Retrofit): DeliveryChatApi = retrofit.newBuilder()
            .baseUrl(BuildConfig.ELIGIBILITY_API_BASE_URL).build().create(DeliveryChatApi::class.java)
    }
}
