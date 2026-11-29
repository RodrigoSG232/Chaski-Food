package com.chaskifood.app.core.notifications

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module @InstallIn(SingletonComponent::class)
internal abstract class NotificationsModule {
    @Binds abstract fun pushTokens(source: FirebasePushTokenSource): PushTokenSource
    @Binds @dagger.multibindings.IntoSet abstract fun sync(contributor: NotificationSyncContributor): com.chaskifood.app.core.sync.SyncContributor
}
