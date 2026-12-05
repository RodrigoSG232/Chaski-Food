package com.chaskifood.app.feature.business.data

import com.chaskifood.app.BuildConfig
import com.chaskifood.app.feature.business.data.remote.AccessConflictApi
import com.chaskifood.app.feature.business.domain.AccessConflictRepository
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import retrofit2.Retrofit

/** F6: módulo propio para no tocar BusinessDataModule (en edición paralela); misma base que el coordinador comercial. */
@Module
@InstallIn(SingletonComponent::class)
abstract class AccessConflictDataModule {
    @Binds abstract fun bindAccessConflictRepository(impl: RemoteAccessConflictRepository): AccessConflictRepository
    companion object {
        @Provides
        fun provideAccessConflictApi(retrofit: Retrofit): AccessConflictApi = retrofit.newBuilder()
            .baseUrl(BuildConfig.ELIGIBILITY_API_BASE_URL).build().create(AccessConflictApi::class.java)
    }
}
