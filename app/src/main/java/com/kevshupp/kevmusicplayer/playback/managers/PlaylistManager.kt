package com.kevshupp.kevmusicplayer.playback.managers

import android.app.Application
import android.content.Context
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.SnapshotStateList
import com.kevshupp.kevmusicplayer.data.AudioFile
import com.kevshupp.kevmusicplayer.playback.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

class PlaylistManager(
    private val application: Application,
    private val localAudioFiles: SnapshotStateList<AudioFile>,
    private val scope: CoroutineScope,
    // Songs with up-to-date play counts, for the smart playlists that rank by listening stats
    private val songsWithStats: () -> List<AudioFile> = { localAudioFiles }
) {
    val playlists = mutableStateMapOf<String, List<AudioFile>>()
    val playlistCovers = mutableStateMapOf<String, String>()
    val smartPlaylists = mutableStateMapOf<String, List<AudioFile>>()
    val smartPlaylistConfigs = mutableStateListOf<SmartPlaylistConfig>()

    fun addSongsToPlaylist(playlistName: String, songIds: List<Long>) {
        val currentList = playlists[playlistName]?.toMutableList() ?: mutableListOf()
        var modified = false
        songIds.forEach { songId ->
            if (!currentList.any { it.id == songId }) {
                val song = localAudioFiles.find { it.id == songId }
                if (song != null) {
                    currentList.add(song)
                    modified = true
                }
            }
        }
        if (modified) {
            playlists[playlistName] = currentList
            editStoredIds(playlistName) { ids -> songIds.forEach { if (it !in ids) ids.add(it) } }
        }
    }

    /**
     * Edits the ids saved for a playlist in place. The in-memory list only holds songs that exist right now,
     * so rewriting the prefs from it would drop ids that a later rescan can still remap (SD re-indexed,
     * card unmounted) and the next backup would lose them for good.
     */
    private fun editStoredIds(playlistName: String, change: (MutableList<Long>) -> Unit) {
        val prefs = application.getSharedPreferences("playlists_prefs", android.content.Context.MODE_PRIVATE)
        val ids = (prefs.getString("playlist_$playlistName", "") ?: "")
            .split(",").mapNotNull { it.trim().toLongOrNull() }.toMutableList()
        change(ids)
        prefs.edit()
            .putString("playlist_$playlistName", ids.joinToString(","))
            .apply()
        // Una carga a medias leyó las listas de antes de este cambio
        if (loadJob?.isActive == true) loadPlaylists()
    }


    /** Fusiones con amigos: listas de solo lectura que se muestran junto a las inteligentes. */
    private var blends: Map<String, List<AudioFile>> = emptyMap()

    fun setBlends(lists: Map<String, List<AudioFile>>) {
        val gone = blends.keys - lists.keys
        blends = lists
        gone.forEach { smartPlaylists.remove(it) }
        smartPlaylists.putAll(lists)
        // Cancela un cálculo en curso que aún tuviera las anteriores
        updateSmartPlaylists(statsOnly = true)
    }

    private var smartPlaylistsJob: kotlinx.coroutines.Job? = null

    /**
     * @param statsOnly true when only listening stats changed (e.g. a song was played). Random mixes are
     * then kept as they are instead of being reshuffled on every track change.
     */
    fun updateSmartPlaylists(statsOnly: Boolean = false) {
        val localFilesCopy = ArrayList(songsWithStats())
        // Snapshot the Compose state here, on the caller's thread, instead of reading it from the IO dispatcher
        val configs = smartPlaylistConfigs.toList()
        val previous = smartPlaylists.toMap()
        val blendsNow = blends
        smartPlaylistsJob?.cancel()
        smartPlaylistsJob = scope.launch {
            val updatedMap = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val tempMap = mutableMapOf<String, List<AudioFile>>()
                val keepRecommendations = previous.filterKeys { it.startsWith("Recomendaciones") }
                tempMap.putAll(keepRecommendations)
                val existingIds by lazy(LazyThreadSafetyMode.NONE) { localFilesCopy.mapTo(HashSet()) { it.id } }

                configs.forEach { config ->
                    val list = if (config.isAdvanced && config.advancedRule != null) {
                        localFilesCopy.filter { config.advancedRule.evaluate(application, it) }
                            .take(config.limit)
                    } else {
                        when (config.rule) {
                            SmartPlaylistRule.MOST_PLAYED -> {
                                localFilesCopy.filter { it.playCount > 0 }
                                    .sortedByDescending { it.playCount }
                                    .take(config.limit)
                            }
                            SmartPlaylistRule.RECENTLY_ADDED -> {
                                localFilesCopy.sortedByDescending { it.dateAdded }
                                    .take(config.limit)
                            }
                            SmartPlaylistRule.PLAYBACK_HISTORY -> {
                                localFilesCopy.filter { it.lastPlayed > 0L }
                                    .sortedByDescending { it.lastPlayed }
                                    .take(config.limit)
                            }
                            SmartPlaylistRule.LONGEST_SONGS -> {
                                localFilesCopy.sortedByDescending { it.duration }
                                    .take(config.limit)
                            }
                            SmartPlaylistRule.SHORTEST_SONGS -> {
                                localFilesCopy.sortedBy { it.duration }
                                    .take(config.limit)
                            }
                            SmartPlaylistRule.NEVER_PLAYED -> {
                                localFilesCopy.filter { it.playCount == 0 }
                                    .sortedBy { it.title.lowercase() }
                                    .take(config.limit)
                            }
                            SmartPlaylistRule.RANDOM_MIX -> {
                                val current = if (statsOnly) previous[config.name]?.filter { it.id in existingIds } else null
                                if (!current.isNullOrEmpty()) {
                                    current
                                } else {
                                    localFilesCopy.shuffled()
                                        .take(config.limit)
                                }
                            }
                        }
                    }
                    tempMap[config.name] = list
                }

                // 4. "Recomendaciones" (Recommendations) based on the user's most played artist
                val artistPlayCounts = localFilesCopy.filter { it.playCount > 0 }
                    .groupBy { it.artist }
                    .mapValues { entry -> entry.value.sumOf { it.playCount } }
                
                val favoriteArtist = artistPlayCounts.maxByOrNull { it.value }?.key
                
                if (favoriteArtist != null) {
                    val artistSongs = localFilesCopy.filter { it.artist == favoriteArtist }
                    val recommendedSongs = artistSongs.sortedBy { it.playCount }.take(15)
                    tempMap["Recomendaciones ($favoriteArtist)"] = recommendedSongs
                } else {
                    val allArtists = localFilesCopy.map { it.artist }.distinct()
                    if (allArtists.isNotEmpty()) {
                        val randomArtist = allArtists.random()
                        val recommendedSongs = localFilesCopy.filter { it.artist == randomArtist }.take(15)
                        tempMap["Recomendaciones ($randomArtist)"] = recommendedSongs
                    } else {
                        tempMap["Recomendaciones"] = emptyList()
                    }
                }
                tempMap.putAll(blendsNow)
                tempMap
            }

            smartPlaylists.clear()
            smartPlaylists.putAll(updatedMap)
        }
    }

    private var loadJob: kotlinx.coroutines.Job? = null

    fun loadPlaylists() {
        loadJob?.cancel()
        loadJob = scope.launch {
            val localFilesCopy = ArrayList(localAudioFiles)
            val result = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                val tempPlaylists = mutableMapOf<String, List<AudioFile>>()
                val tempCovers = mutableMapOf<String, String>()
                val tempConfigs = mutableListOf<SmartPlaylistConfig>()
                
                val prefs = application.getSharedPreferences("playlists_prefs", android.content.Context.MODE_PRIVATE)
                val names = prefs.getStringSet("playlist_names", emptySet()) ?: emptySet()
                val songsMap = localFilesCopy.associateBy { it.id }
                
                names.forEach { name ->
                    val idsStr = prefs.getString("playlist_$name", "") ?: ""
                    if (idsStr.isNotBlank()) {
                        val ids = idsStr.split(",").mapNotNull { it.toLongOrNull() }
                        val songs = ids.mapNotNull { id ->
                            songsMap[id] ?: com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.audioFileFor(application, id)
                        }
                        tempPlaylists[name] = songs
                    } else {
                        tempPlaylists[name] = emptyList()
                    }

                    val cover = prefs.getString("playlist_cover_$name", null)
                    if (cover != null) {
                        tempCovers[name] = cover
                    }
                }

                val smartNames = prefs.getStringSet("smart_playlist_names", emptySet()) ?: emptySet()
                smartNames.forEach { name ->
                    val jsonString = prefs.getString("smart_playlist_config_$name", null)
                    if (jsonString != null) {
                        try {
                            val json = JSONObject(jsonString)
                            val rule = SmartPlaylistRule.valueOf(json.getString("rule"))
                            val limit = json.getInt("limit")
                            val isAdvanced = json.optBoolean("isAdvanced", false)
                            val advancedRule = if (isAdvanced && json.has("advancedRule")) {
                                SmartRuleNode.fromJson(json.getJSONObject("advancedRule"))
                            } else null
                            tempConfigs.add(SmartPlaylistConfig(name, rule, limit, isAdvanced, advancedRule))
                        } catch (e: Exception) {
                            e.printStackTrace()
                        }
                    }
                }
                Triple(tempPlaylists, tempCovers, tempConfigs)
            }
            
            playlists.clear()
            playlists.putAll(result.first)
            playlistCovers.clear()
            playlistCovers.putAll(result.second)
            smartPlaylistConfigs.clear()
            smartPlaylistConfigs.addAll(result.third)
            
            updateSmartPlaylists()
        }
    }

    fun createPlaylist(name: String) {
        if (name.isBlank()) return
        val prefs = application.getSharedPreferences("playlists_prefs", android.content.Context.MODE_PRIVATE)
        val names = (prefs.getStringSet("playlist_names", emptySet()) ?: emptySet()).toMutableSet()
        // The heart button calls this whenever "Favoritos" is missing from memory; never empty a saved list
        if (!names.add(name)) {
            if (!playlists.containsKey(name)) loadPlaylists()
            return
        }
        prefs.edit()
            .putStringSet("playlist_names", names)
            .putString("playlist_$name", "")
            .apply()
        playlists[name] = emptyList()
    }

    fun createSmartPlaylist(name: String, rule: SmartPlaylistRule, limit: Int, isAdvanced: Boolean = false, advancedRule: SmartRuleNode? = null) {
        if (name.isBlank()) return
        val prefs = application.getSharedPreferences("playlists_prefs", android.content.Context.MODE_PRIVATE)
        val names = (prefs.getStringSet("smart_playlist_names", emptySet()) ?: emptySet()).toMutableSet()
        names.add(name)
        
        val json = JSONObject()
        json.put("name", name)
        json.put("rule", rule.name)
        json.put("limit", limit)
        json.put("isAdvanced", isAdvanced)
        if (isAdvanced && advancedRule != null) {
            json.put("advancedRule", advancedRule.toJson())
        }
        
        prefs.edit()
            .putStringSet("smart_playlist_names", names)
            .putString("smart_playlist_config_$name", json.toString())
            .apply()
            
        smartPlaylistConfigs.add(SmartPlaylistConfig(name, rule, limit, isAdvanced, advancedRule))
        updateSmartPlaylists()
    }

    fun setPlaylistCover(name: String, imageUriStr: String) {
        val prefs = application.getSharedPreferences("playlists_prefs", android.content.Context.MODE_PRIVATE)
        prefs.edit().putString("playlist_cover_$name", imageUriStr).apply()
        playlistCovers[name] = imageUriStr
    }

    fun addSongToPlaylist(playlistName: String, songId: Long) {
        val currentList = playlists[playlistName]?.toMutableList() ?: mutableListOf()
        if (currentList.any { it.id == songId }) return
        val song = localAudioFiles.find { it.id == songId }
            ?: com.kevshupp.kevmusicplayer.data.telegram.OnDemandTracks.audioFileFor(application, songId) ?: return
        currentList.add(song)
        playlists[playlistName] = currentList
        editStoredIds(playlistName) { ids -> if (songId !in ids) ids.add(songId) }
    }

    fun removeSongFromPlaylist(playlistName: String, songId: Long) {
        val currentList = playlists[playlistName]?.toMutableList() ?: return
        currentList.removeAll { it.id == songId }
        playlists[playlistName] = currentList
        editStoredIds(playlistName) { ids -> ids.removeAll { it == songId } }
    }

    fun deletePlaylist(name: String) {
        val prefs = application.getSharedPreferences("playlists_prefs", android.content.Context.MODE_PRIVATE)
        
        val smartNames = (prefs.getStringSet("smart_playlist_names", emptySet()) ?: emptySet()).toMutableSet()
        if (smartNames.contains(name)) {
            smartNames.remove(name)
            prefs.edit()
                .putStringSet("smart_playlist_names", smartNames)
                .remove("smart_playlist_config_$name")
                .apply()
            smartPlaylistConfigs.removeAll { it.name == name }
            smartPlaylists.remove(name)
            return
        }

        val names = (prefs.getStringSet("playlist_names", emptySet()) ?: emptySet()).toMutableSet()
        names.remove(name)

        // Delete local cover file if exists
        val coverPath = prefs.getString("playlist_cover_$name", null)
        if (coverPath != null) {
            try {
                val file = java.io.File(coverPath)
                if (file.exists()) file.delete()
            } catch (e: Exception) {
                e.printStackTrace()
            }
        }

        prefs.edit()
            .putStringSet("playlist_names", names)
            .remove("playlist_$name")
            .remove("playlist_cover_$name")
            .apply()
        playlists.remove(name)
        playlistCovers.remove(name)
    }


}
