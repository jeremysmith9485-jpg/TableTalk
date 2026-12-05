package com.tabletalk.app.data

import com.tabletalk.app.model.NoteTabDoc
import com.tabletalk.app.model.NotesWorkspaceState
import com.tabletalk.app.model.SheetInkEngine
import com.tabletalk.app.model.SheetInkPage
import com.tabletalk.app.network.TableJsonArr
import com.tabletalk.app.network.TableJsonObj
import java.io.File
import java.util.UUID

/**
 * Local JSON persistence for the multi-tab Notes workspace (`Session Log`, `NPCs`, `Quests`,
 * `Scratchpad`, and user-created tabs) including per-note text and vector Sketch Mode ink.
 */
class NotesStore(
    val rootDir: File,
) {
    private val notesFile: File
        get() = File(rootDir, "notes.json")

    @Synchronized
    fun loadWorkspace(): NotesWorkspaceState {
        if (!notesFile.exists()) {
            val seeded = seedDefaultNotes()
            saveInternal(seeded)
            return seeded
        }
        return runCatching {
            val raw = notesFile.readText(Charsets.UTF_8)
            val root = TableJsonObj.parseObject(raw)
            val arr = root.optArr("notes")
            val list = ArrayList<NoteTabDoc>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.getObj(i)
                    val id = obj.optString("id")
                    if (id.isNotBlank()) {
                        val inkObj = obj.optObj("sketchInk")
                        val ink = if (inkObj != null) {
                            SheetInkEngine.fromJson(inkObj.toJsonString(), id)
                        } else {
                            SheetInkPage(pageId = id)
                        }
                        list.add(
                            NoteTabDoc(
                                id = id,
                                title = obj.optString("title", "Note"),
                                bodyText = obj.optString("bodyText", ""),
                                sketchMode = obj.optBoolean("sketchMode", false),
                                sketchInk = ink,
                                updatedAtMs = obj.optLong("updatedAtMs", 0L),
                            ),
                        )
                    }
                }
            }
            if (list.isEmpty()) {
                val seeded = seedDefaultNotes()
                saveInternal(seeded)
                return@runCatching seeded
            }
            val rawActiveId = root.optString("activeNoteId").takeIf { it.isNotBlank() }
            val active = list.firstOrNull { it.id == rawActiveId } ?: list.first()
            NotesWorkspaceState(
                notes = list,
                activeNoteId = active.id,
            )
        }.getOrElse {
            val seeded = seedDefaultNotes()
            saveInternal(seeded)
            seeded
        }
    }

    @Synchronized
    fun selectNote(noteId: String): NotesWorkspaceState {
        val current = loadWorkspace()
        if (current.notes.none { it.id == noteId }) return current
        val next = current.copy(activeNoteId = noteId)
        saveInternal(next)
        return next
    }

    @Synchronized
    fun createNote(title: String): NotesWorkspaceState {
        val current = loadWorkspace()
        val id = newId()
        val resolvedTitle = title.trim().ifBlank { "Note ${current.notes.size + 1}" }
        val created = NoteTabDoc(
            id = id,
            title = resolvedTitle,
            bodyText = "",
            sketchMode = false,
            sketchInk = SheetInkPage(pageId = id),
            updatedAtMs = System.currentTimeMillis(),
        )
        val next = current.copy(
            notes = current.notes + created,
            activeNoteId = created.id,
        )
        saveInternal(next)
        return next
    }

    @Synchronized
    fun renameNote(noteId: String, newTitle: String): NotesWorkspaceState {
        val current = loadWorkspace()
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) return current
        val next = current.copy(
            notes = current.notes.map { n ->
                if (n.id == noteId) n.copy(title = trimmed, updatedAtMs = System.currentTimeMillis()) else n
            },
        )
        saveInternal(next)
        return next
    }

    @Synchronized
    fun deleteNote(noteId: String): NotesWorkspaceState {
        val current = loadWorkspace()
        val remaining = current.notes.filterNot { it.id == noteId }
        val ensured = if (remaining.isEmpty()) seedDefaultNotes().notes else remaining
        val nextActive = if (current.activeNoteId == noteId) ensured.firstOrNull()?.id else current.activeNoteId
        val next = current.copy(notes = ensured, activeNoteId = nextActive)
        saveInternal(next)
        return next
    }

    @Synchronized
    fun updateNoteBody(noteId: String, bodyText: String): NotesWorkspaceState {
        val current = loadWorkspace()
        val next = current.copy(
            notes = current.notes.map { n ->
                if (n.id == noteId) n.copy(bodyText = bodyText, updatedAtMs = System.currentTimeMillis()) else n
            },
        )
        saveInternal(next)
        return next
    }

    @Synchronized
    fun setSketchMode(noteId: String, sketchMode: Boolean): NotesWorkspaceState {
        val current = loadWorkspace()
        val next = current.copy(
            notes = current.notes.map { n ->
                if (n.id == noteId) n.copy(sketchMode = sketchMode, updatedAtMs = System.currentTimeMillis()) else n
            },
        )
        saveInternal(next)
        return next
    }

    @Synchronized
    fun saveNoteSketch(noteId: String, ink: SheetInkPage): NotesWorkspaceState {
        val current = loadWorkspace()
        val normalizedInk = ink.copy(pageId = noteId)
        val next = current.copy(
            notes = current.notes.map { n ->
                if (n.id == noteId) n.copy(sketchInk = normalizedInk, updatedAtMs = System.currentTimeMillis()) else n
            },
        )
        saveInternal(next)
        return next
    }

    private fun seedDefaultNotes(): NotesWorkspaceState {
        val now = System.currentTimeMillis()
        val tabs = listOf(
            NoteTabDoc(id = "note_session_log", title = "Session Log", updatedAtMs = now),
            NoteTabDoc(id = "note_npcs", title = "NPCs", updatedAtMs = now),
            NoteTabDoc(id = "note_quests", title = "Quests", updatedAtMs = now),
            NoteTabDoc(id = "note_scratchpad", title = "Scratchpad", updatedAtMs = now),
        )
        return NotesWorkspaceState(notes = tabs, activeNoteId = tabs.first().id)
    }

    private fun saveInternal(state: NotesWorkspaceState) {
        rootDir.mkdirs()
        val arr = TableJsonArr()
        for (n in state.notes) {
            val inkObj = runCatching {
                TableJsonObj.parseObject(SheetInkEngine.toJson(n.sketchInk.copy(pageId = n.id)))
            }.getOrNull()
            arr.add(
                TableJsonObj()
                    .put("id", n.id)
                    .put("title", n.title)
                    .put("bodyText", n.bodyText)
                    .put("sketchMode", n.sketchMode)
                    .put("updatedAtMs", n.updatedAtMs)
                    .put("sketchInk", inkObj),
            )
        }
        val root = TableJsonObj()
            .put("version", 1)
            .put("activeNoteId", state.activeNoteId)
            .put("notes", arr)
        writeBytesAtomic(notesFile, root.toJsonString().toByteArray(Charsets.UTF_8))
    }

    private fun writeBytesAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun newId(): String =
        "note_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    companion object {
        fun defaultDesktopRootDir(): File {
            val os = System.getProperty("os.name").orEmpty().lowercase()
            val baseDir = when {
                os.contains("win") -> {
                    val localAppData = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                        ?: System.getProperty("user.home")
                    File(localAppData, "TableTalk")
                }
                os.contains("mac") -> {
                    File(File(System.getProperty("user.home"), "Library/Application Support"), "TableTalk")
                }
                else -> {
                    val xdgData = System.getenv("XDG_DATA_HOME")?.takeIf { it.isNotBlank() }
                        ?: File(System.getProperty("user.home"), ".local/share").absolutePath
                    File(xdgData, "TableTalk")
                }
            }
            return File(baseDir, "notes")
        }
    }
}
