/*
 * YumaPlayer (2026) | Modified work by MuwMix
 * ArchiveTune (2026) | Original work by © Rukamori
 * GPL-3.0 License | Contributors: see git history
 */

package moe.rukamori.archivetune.di

import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton
import moe.rukamori.archivetune.security.SecureVault
import moe.rukamori.archivetune.spotify.SpotifyPlaylistImporter
import moe.rukamori.archivetune.tidal.TidalApiClient
import moe.rukamori.archivetune.tidal.TidalAuthManager

@Module
@InstallIn(SingletonComponent::class)
object TidalModule {

    @Provides
    @Singleton
    fun provideTidalApiClient(
        secureVault: SecureVault,
    ): TidalApiClient {
        // This will be created dynamically with tokens from SecureVault
        return TidalApiClient("", "BR")
    }

    @Provides
    @Singleton
    fun provideTidalAuthManager(): TidalAuthManager {
        return TidalAuthManager
    }

    @Provides
    @Singleton
    fun provideSpotifyPlaylistImporter(
        tidalApiClient: TidalApiClient,
    ): SpotifyPlaylistImporter {
        return SpotifyPlaylistImporter("", tidalApiClient)
    }
}