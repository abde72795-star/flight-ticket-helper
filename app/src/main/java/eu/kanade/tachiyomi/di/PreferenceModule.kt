package eu.kanade.tachiyomi.di

import android.app.Application
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.connections.service.ConnectionsPreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.tachiyomi.core.security.PrivacyPreferences
import eu.kanade.tachiyomi.core.security.SecurityPreferences
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.translate.BingWebTranslator
import eu.kanade.tachiyomi.ui.reader.translate.CaiyunWebTranslator
import eu.kanade.tachiyomi.ui.reader.translate.GoogleWebTranslator
import eu.kanade.tachiyomi.ui.reader.translate.TextStylePreferences
import eu.kanade.tachiyomi.ui.reader.translate.TextTranslator
import eu.kanade.tachiyomi.ui.reader.translate.TranslationPreferences
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiClient
import eu.kanade.tachiyomi.ui.reader.translate.ai.AiProfileStore
import eu.kanade.tachiyomi.ui.reader.translate.ai.AndroidKeyVault
import eu.kanade.tachiyomi.ui.reader.translate.ai.KeyVault
import eu.kanade.tachiyomi.ui.reader.translate.font.FontStore
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.storage.AndroidStorageFolderProvider
import tachiyomi.domain.backup.service.BackupPreferences
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.service.HistoryPreferences
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.storage.service.StoragePreferences
import tachiyomi.domain.updates.service.UpdatesPreferences
import uy.kohesive.injekt.api.InjektModule
import uy.kohesive.injekt.api.InjektRegistrar
import uy.kohesive.injekt.api.addSingletonFactory
import uy.kohesive.injekt.api.get

class PreferenceModule(val app: Application) : InjektModule {

    override fun InjektRegistrar.registerInjectables() {
        addSingletonFactory<PreferenceStore> {
            AndroidPreferenceStore(app)
        }
        addSingletonFactory {
            NetworkPreferences(
                preferenceStore = get(),
            )
        }
        addSingletonFactory {
            SourcePreferences(get())
        }
        addSingletonFactory {
            SecurityPreferences(get())
        }
        addSingletonFactory {
            PrivacyPreferences(get())
        }
        addSingletonFactory {
            LibraryPreferences(get())
        }
        addSingletonFactory {
            UpdatesPreferences(get())
        }
        // KMK -->
        addSingletonFactory {
            HistoryPreferences(get())
        }
        addSingletonFactory {
            TranslationPreferences(get())
        }
        addSingletonFactory {
            TextStylePreferences(get())
        }
        addSingletonFactory {
            FontStore(get<Application>(), get(), get<NetworkHelper>().client)
        }
        addSingletonFactory<KeyVault> {
            AndroidKeyVault(get<Application>())
        }
        addSingletonFactory {
            AiProfileStore(get(), get())
        }
        addSingletonFactory {
            AiClient(get<NetworkHelper>().client)
        }
        addSingletonFactory {
            TextTranslator(get(), get(), get(), GoogleWebTranslator(get<NetworkHelper>().client), BingWebTranslator(get<NetworkHelper>().client), CaiyunWebTranslator(get<NetworkHelper>().client))
        }
        // KMK <--
        addSingletonFactory {
            ReaderPreferences(get())
        }
        addSingletonFactory {
            TrackPreferences(get())
        }
        addSingletonFactory {
            DownloadPreferences(get())
        }
        addSingletonFactory {
            BackupPreferences(get())
        }
        addSingletonFactory {
            StoragePreferences(
                folderProvider = get<AndroidStorageFolderProvider>(),
                preferenceStore = get(),
            )
        }
        addSingletonFactory {
            UiPreferences(get())
        }
        addSingletonFactory {
            BasePreferences(app, get())
        }
        // AM (CONNECTIONS) -->
        addSingletonFactory { ConnectionsPreferences(get()) }
        // <-- AM (CONNECTIONS)

        addSingletonFactory {
            SyncPreferences(get())
        }
    }
}
