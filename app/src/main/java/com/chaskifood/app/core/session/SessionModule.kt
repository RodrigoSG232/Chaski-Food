package com.chaskifood.app.core.session

import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds

/** Declares the (possibly empty) set of account-scoped local stores cleared on explicit sign-out. */
@Module
@InstallIn(SingletonComponent::class)
abstract class SessionModule {
    @Multibinds abstract fun accountScopedStores(): Set<AccountScopedStore>
}
