package com.chaskifood.app.feature.assistant.data

import com.chaskifood.app.BuildConfig
import com.chaskifood.app.feature.assistant.domain.*
import com.chaskifood.app.feature.cart.data.CartSessionSource
import com.google.firebase.functions.FirebaseFunctions
import com.google.firebase.functions.FirebaseFunctionsException
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull

internal class FirebaseAssistantRepository @Inject constructor(
    private val functions: FirebaseFunctions, private val sessions: CartSessionSource,
) : AssistantRepository {
    override suspend fun send(request: AssistantRequest): AssistantAnswer {
        val opened = sessions.current()
        if (opened.uid == null) throw AssistantUnavailable("Inicia sesión para usar el asistente.")
        try {
            val result = withTimeoutOrNull(40_000) {
                functions.getHttpsCallable("foodAssistant").call(buildMap<String, Any> {
                    put("requestId", request.requestId); put("body", request.text)
                    request.addressId?.let { put("addressId", it) }
                    request.addressVersion?.let { put("addressVersion", it) }
                    put("history", request.history.takeLast(8).map { mapOf(
                        "role" to if (it.fromUser) "user" else "assistant", "text" to it.text.take(1500),
                    ) })
                }).await()
            } ?: throw AssistantUnavailable("La consulta tardó demasiado. Puedes reintentar o seguir en Buscar.", retryable = true)
            if (!sessions.isCurrent(opened)) throw AssistantUnavailable("La sesión cambió. Vuelve a abrir el asistente.")
            val data = result.data as? Map<*, *> ?: error("Invalid assistant response")
            require((data["contractVersion"] as? Number)?.toInt() == 1)
            val mode = data["mode"] as? String
            require(mode in setOf("GEMINI", "CATALOG"))
            val text = (data["answer"] as? String)?.takeIf { it.isNotBlank() && it.length <= 1500 }
                ?: error("Missing assistant answer")
            val rawOffers = data["offers"] as? List<*> ?: error("Missing offers")
            require(rawOffers.size <= 3)
            val offers = rawOffers.map { raw ->
                val o = raw as? Map<*, *> ?: error("Invalid offer")
                fun field(key: String) = (o[key] as? String)?.takeIf { it.isNotBlank() } ?: error("Invalid field")
                val storeId = field("storeId"); val productId = field("productId")
                require(storeId.matches(Regex("[A-Za-z0-9_-]{1,128}")) && productId.matches(Regex("[A-Za-z0-9_-]{1,128}")))
                val price = (o["priceMinor"] as? Number)?.toDouble() ?: error("Missing price")
                require(price.isFinite() && price > 0 && price <= 9_007_199_254_740_991.0 && price == price.toLong().toDouble())
                AssistantOffer(storeId, productId, field("storeName"), field("productName"), price.toLong())
            }
            // Missing stores is compatible with replies cached before location-aware suggestions.
            val rawStores = if (data.containsKey("stores")) data["stores"] as? List<*> ?: error("Invalid stores") else emptyList<Any>()
            require(rawStores.size <= 5 && (rawStores.isEmpty() || offers.isEmpty()))
            val stores = rawStores.map { raw ->
                val s = raw as? Map<*, *> ?: error("Invalid store")
                val id = s["storeId"] as? String ?: error("Missing store id")
                val name = (s["name"] as? String)?.takeIf { it.isNotBlank() && it.length <= 100 } ?: error("Missing store name")
                val distance = (s["distanceKm"] as? Number)?.toDouble() ?: error("Missing distance")
                require(id.matches(Regex("[A-Za-z0-9_-]{1,128}")) && distance.isFinite() && distance >= 0)
                AssistantStore(id, name, distance)
            }
            return AssistantAnswer(text, offers, mode == "GEMINI", stores)
        } catch (c: CancellationException) { throw c }
        catch (e: AssistantUnavailable) { throw e }
        catch (e: FirebaseFunctionsException) {
            throw AssistantUnavailable(when (e.code) {
                FirebaseFunctionsException.Code.UNAUTHENTICATED -> "Inicia sesión para usar el asistente."
                FirebaseFunctionsException.Code.PERMISSION_DENIED -> "No se pudo autorizar la consulta con tu cuenta."
                FirebaseFunctionsException.Code.FAILED_PRECONDITION -> when ((e.details as? Map<*, *>)?.get("code")) {
                    "ADDRESS_REQUIRED" -> "Selecciona una dirección guardada para consultar locales con cobertura."
                    "ADDRESS_CHANGED" -> "La dirección se actualizó. Vuelve a seleccionarla y envía un nuevo mensaje."
                    else -> "El asistente todavía no está activado en este entorno."
                }
                FirebaseFunctionsException.Code.NOT_FOUND -> "El asistente aún no está publicado. Puedes continuar en Buscar."
                FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED -> "El servicio está ocupado temporalmente. Inténtalo más tarde."
                else -> "El asistente no pudo responder. Prueba un nuevo mensaje o continúa en Buscar."
            }, retryable = e.code in setOf(FirebaseFunctionsException.Code.DEADLINE_EXCEEDED, FirebaseFunctionsException.Code.INTERNAL))
        } catch (_: Exception) {
            throw AssistantUnavailable("No pudimos conectar con el asistente. Revisa tu conexión o continúa en Buscar.", retryable = true)
        }
    }
}

@Module @InstallIn(SingletonComponent::class)
internal abstract class AssistantDataModule {
    @Binds abstract fun repository(impl: FirebaseAssistantRepository): AssistantRepository
    companion object {
        @Provides @Singleton fun functions(): FirebaseFunctions = FirebaseFunctions.getInstance("southamerica-west1").also {
            if (BuildConfig.FIREBASE_MODE == "LOCAL") it.useEmulator(BuildConfig.EMULATOR_HOST, 5001)
        }
    }
}
