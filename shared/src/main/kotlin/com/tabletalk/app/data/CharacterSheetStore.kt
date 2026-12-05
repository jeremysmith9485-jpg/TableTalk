package com.tabletalk.app.data

import com.tabletalk.app.model.CharacterSheetDoc
import com.tabletalk.app.model.CharacterSheetLibrary
import com.tabletalk.app.model.CharacterSheetPage
import com.tabletalk.app.model.MapSnapshotRenderer
import com.tabletalk.app.model.RenderedMapImage
import com.tabletalk.app.model.SheetInkEngine
import com.tabletalk.app.model.SheetInkPage
import com.tabletalk.app.network.TableJsonArr
import com.tabletalk.app.network.TableJsonObj
import com.tabletalk.app.vision.AspectRatioPreset
import com.tabletalk.app.vision.DocumentEnhanceMode
import java.io.File
import java.util.UUID

/**
 * Persistent local storage for multi-character, multi-page scanned character sheets.
 * Stores metadata in `<rootDir>/library.json` and flattened upright PNG pages under
 * `<rootDir>/<characterId>/<pageId>.png`.
 */
class CharacterSheetStore(
    val rootDir: File,
) {
    private val metadataFile: File
        get() = File(rootDir, "library.json")

    @Synchronized
    fun loadLibrary(): CharacterSheetLibrary {
        if (!metadataFile.exists()) {
            return CharacterSheetLibrary()
        }
        return runCatching {
            val raw = metadataFile.readText(Charsets.UTF_8)
            val root = TableJsonObj.parseObject(raw)
            val charArr = root.optArr("characters")
            val characters = buildList {
                if (charArr != null) {
                    for (i in 0 until charArr.length()) {
                        val cObj = charArr.getObj(i)
                        val charId = cObj.optString("id")
                        if (charId.isNotBlank()) {
                            val pagesArr = cObj.optArr("pages")
                            val pages = buildList {
                                if (pagesArr != null) {
                                    for (j in 0 until pagesArr.length()) {
                                        val pObj = pagesArr.getObj(j)
                                        val id = pObj.optString("id")
                                        if (id.isNotBlank()) {
                                            val pngFileName = pObj.optString("pngFileName").ifBlank { "$id.png" }
                                            add(
                                                CharacterSheetPage(
                                                    id = id,
                                                    title = pObj.optString("title", "Page ${size + 1}"),
                                                    pngFileName = pngFileName,
                                                    width = pObj.optInt("width", 0),
                                                    height = pObj.optInt("height", 0),
                                                    enhanceMode = DocumentEnhanceMode.fromWire(pObj.optString("enhanceMode")),
                                                    aspectPreset = parseAspectPreset(pObj.optString("aspectPreset")),
                                                    quarterTurns = pObj.optInt("quarterTurns", 0),
                                                    createdAtMs = pObj.optLong("createdAtMs", 0L),
                                                    inkFileName = pObj.optString("inkFileName").takeIf { it.isNotBlank() },
                                                ),
                                            )
                                        }
                                    }
                                }
                            }
                            add(
                                CharacterSheetDoc(
                                    id = charId,
                                    characterName = cObj.optString("characterName", "Character"),
                                    subtitle = cObj.optString("subtitle", ""),
                                    pages = pages,
                                    updatedAtMs = cObj.optLong("updatedAtMs", 0L),
                                ),
                            )
                        }
                    }
                }
            }
            val rawActiveCharId = root.optString("activeCharacterId").takeIf { it.isNotBlank() }
            val activeChar = characters.firstOrNull { it.id == rawActiveCharId } ?: characters.firstOrNull()
            val rawActivePageId = root.optString("activePageId").takeIf { it.isNotBlank() }
            val activePage = activeChar?.pages?.firstOrNull { it.id == rawActivePageId }
                ?: activeChar?.pages?.firstOrNull()
            CharacterSheetLibrary(
                characters = characters,
                activeCharacterId = activeChar?.id,
                activePageId = activePage?.id,
            )
        }.getOrElse {
            CharacterSheetLibrary()
        }
    }

    fun pageFile(characterId: String, page: CharacterSheetPage): File {
        val safeCharId = sanitizeId(characterId)
        val safeFile = File(page.pngFileName).name.ifBlank { "${page.id}.png" }
        return File(File(rootDir, safeCharId), safeFile)
    }

    fun inkFile(characterId: String, page: CharacterSheetPage): File {
        val safeCharId = sanitizeId(characterId)
        val rawName = page.inkFileName?.takeIf { it.isNotBlank() } ?: "${page.id}.ink.json"
        val safeName = File(rawName).name.ifBlank { "${page.id}.ink.json" }
        return File(File(rootDir, safeCharId), safeName)
    }

    @Synchronized
    fun loadInkPage(characterId: String, page: CharacterSheetPage): SheetInkPage {
        val file = inkFile(characterId, page)
        if (!file.exists()) {
            return SheetInkPage(pageId = page.id)
        }
        return runCatching {
            SheetInkEngine.fromJson(file.readText(Charsets.UTF_8), page.id)
        }.getOrElse {
            SheetInkPage(pageId = page.id)
        }
    }

    /**
     * Persists the non-destructive vector ink & stamp layer (`<pageId>.ink.json`) alongside
     * the flattened sheet page without ever modifying `<pageId>.png`.
     */
    @Synchronized
    fun saveInkPage(
        characterId: String,
        page: CharacterSheetPage,
        ink: SheetInkPage,
    ): CharacterSheetLibrary {
        val file = inkFile(characterId, page)
        writeBytesAtomic(file, SheetInkEngine.toJson(ink).toByteArray(Charsets.UTF_8))

        val current = loadLibrary()
        if (page.inkFileName == file.name) {
            return current
        }
        val nextChars = current.characters.map { ch ->
            if (ch.id == characterId) {
                ch.copy(
                    pages = ch.pages.map { p ->
                        if (p.id == page.id) p.copy(inkFileName = file.name) else p
                    },
                    updatedAtMs = System.currentTimeMillis(),
                )
            } else {
                ch
            }
        }
        val updated = current.copy(characters = nextChars)
        saveLibraryInternal(updated)
        return updated
    }

    @Synchronized
    fun createCharacter(
        name: String,
        subtitle: String = "",
    ): CharacterSheetLibrary {
        val current = loadLibrary()
        val trimmedName = name.trim().ifBlank { "Character ${current.characters.size + 1}" }
        val newChar = CharacterSheetDoc(
            id = newId("char"),
            characterName = trimmedName,
            subtitle = subtitle.trim(),
            pages = emptyList(),
            updatedAtMs = System.currentTimeMillis(),
        )
        File(rootDir, newChar.id).mkdirs()
        val updated = current.copy(
            characters = current.characters + newChar,
            activeCharacterId = newChar.id,
            activePageId = null,
            statusMessage = "Created character \"${newChar.characterName}\".",
        )
        saveLibraryInternal(updated)
        return updated
    }

    @Synchronized
    fun renameCharacter(
        characterId: String,
        newName: String,
        newSubtitle: String? = null,
    ): CharacterSheetLibrary {
        val current = loadLibrary()
        val trimmed = newName.trim()
        if (trimmed.isBlank()) return current
        val nextChars = current.characters.map { ch ->
            if (ch.id == characterId) {
                ch.copy(
                    characterName = trimmed,
                    subtitle = newSubtitle?.trim() ?: ch.subtitle,
                    updatedAtMs = System.currentTimeMillis(),
                )
            } else {
                ch
            }
        }
        val updated = current.copy(characters = nextChars, statusMessage = "Renamed character to \"$trimmed\".")
        saveLibraryInternal(updated)
        return updated
    }

    @Synchronized
    fun deleteCharacter(characterId: String): CharacterSheetLibrary {
        val current = loadLibrary()
        val remaining = current.characters.filterNot { it.id == characterId }
        val charDir = File(rootDir, sanitizeId(characterId))
        if (charDir.exists()) {
            charDir.deleteRecursively()
        }
        val nextActiveChar = remaining.firstOrNull { it.id == current.activeCharacterId } ?: remaining.firstOrNull()
        val nextActivePage = nextActiveChar?.pages?.firstOrNull()
        val updated = current.copy(
            characters = remaining,
            activeCharacterId = nextActiveChar?.id,
            activePageId = nextActivePage?.id,
            statusMessage = "Deleted character sheet.",
        )
        saveLibraryInternal(updated)
        return updated
    }

    @Synchronized
    fun selectCharacter(characterId: String): CharacterSheetLibrary {
        val current = loadLibrary()
        val target = current.characters.firstOrNull { it.id == characterId } ?: return current
        val updated = current.copy(
            activeCharacterId = target.id,
            activePageId = target.pages.firstOrNull()?.id,
            statusMessage = null,
        )
        saveLibraryInternal(updated)
        return updated
    }

    @Synchronized
    fun selectPage(characterId: String, pageId: String): CharacterSheetLibrary {
        val current = loadLibrary()
        val target = current.characters.firstOrNull { it.id == characterId } ?: return current
        val page = target.pages.firstOrNull { it.id == pageId } ?: return current
        val updated = current.copy(
            activeCharacterId = target.id,
            activePageId = page.id,
            statusMessage = null,
        )
        saveLibraryInternal(updated)
        return updated
    }

    @Synchronized
    fun addFlattenedPage(
        characterId: String?,
        rendered: RenderedMapImage,
        title: String = "",
        enhanceMode: DocumentEnhanceMode = DocumentEnhanceMode.CLEAN_PAPER,
        aspectPreset: AspectRatioPreset = AspectRatioPreset.LETTER_PORTRAIT,
        quarterTurns: Int = 0,
    ): CharacterSheetLibrary {
        var current = loadLibrary()
        var targetChar = current.characters.firstOrNull { it.id == characterId }
            ?: current.activeCharacter
        if (targetChar == null) {
            current = createCharacter("Character 1")
            targetChar = current.activeCharacter!!
        }

        val pageId = newId("page")
        val pngFileName = "$pageId.png"
        val charDir = File(rootDir, sanitizeId(targetChar.id))
        charDir.mkdirs()

        val pngBytes = MapSnapshotRenderer.encodePng(rendered)
        val outFile = File(charDir, pngFileName)
        writeBytesAtomic(outFile, pngBytes)

        val resolvedTitle = title.trim().ifBlank { "Page ${targetChar.pages.size + 1}" }
        val newPage = CharacterSheetPage(
            id = pageId,
            title = resolvedTitle,
            pngFileName = pngFileName,
            width = rendered.width,
            height = rendered.height,
            enhanceMode = enhanceMode,
            aspectPreset = aspectPreset,
            quarterTurns = ((quarterTurns % 4) + 4) % 4,
            createdAtMs = System.currentTimeMillis(),
            inkFileName = null,
        )

        val nextChars = current.characters.map { ch ->
            if (ch.id == targetChar.id) {
                ch.copy(
                    pages = ch.pages + newPage,
                    updatedAtMs = System.currentTimeMillis(),
                )
            } else {
                ch
            }
        }
        val updated = current.copy(
            characters = nextChars,
            activeCharacterId = targetChar.id,
            activePageId = newPage.id,
            statusMessage = "Saved \"$resolvedTitle\" (${rendered.width}×${rendered.height}).",
        )
        saveLibraryInternal(updated)
        return updated
    }

    @Synchronized
    fun reorderPage(
        characterId: String,
        fromIndex: Int,
        toIndex: Int,
    ): CharacterSheetLibrary {
        val current = loadLibrary()
        val target = current.characters.firstOrNull { it.id == characterId } ?: return current
        if (fromIndex !in target.pages.indices || toIndex !in target.pages.indices || fromIndex == toIndex) {
            return current
        }
        val mutable = target.pages.toMutableList()
        val moved = mutable.removeAt(fromIndex)
        mutable.add(toIndex, moved)
        val nextChars = current.characters.map { ch ->
            if (ch.id == characterId) {
                ch.copy(pages = mutable, updatedAtMs = System.currentTimeMillis())
            } else {
                ch
            }
        }
        val updated = current.copy(
            characters = nextChars,
            statusMessage = "Moved \"${moved.title}\" to page ${toIndex + 1}.",
        )
        saveLibraryInternal(updated)
        return updated
    }

    @Synchronized
    fun renamePage(
        characterId: String,
        pageId: String,
        newTitle: String,
    ): CharacterSheetLibrary {
        val current = loadLibrary()
        val trimmed = newTitle.trim()
        if (trimmed.isBlank()) return current
        val nextChars = current.characters.map { ch ->
            if (ch.id == characterId) {
                ch.copy(
                    pages = ch.pages.map { p -> if (p.id == pageId) p.copy(title = trimmed) else p },
                    updatedAtMs = System.currentTimeMillis(),
                )
            } else {
                ch
            }
        }
        val updated = current.copy(characters = nextChars)
        saveLibraryInternal(updated)
        return updated
    }

    @Synchronized
    fun deletePage(
        characterId: String,
        pageId: String,
    ): CharacterSheetLibrary {
        val current = loadLibrary()
        val target = current.characters.firstOrNull { it.id == characterId } ?: return current
        val removed = target.pages.firstOrNull { it.id == pageId } ?: return current
        val removedIdx = target.pages.indexOf(removed)

        val pngFile = pageFile(characterId, removed)
        if (pngFile.exists()) pngFile.delete()
        val inkFileTarget = inkFile(characterId, removed)
        if (inkFileTarget.exists()) inkFileTarget.delete()

        val remainingPages = target.pages.filterNot { it.id == pageId }
        val nextChars = current.characters.map { ch ->
            if (ch.id == characterId) {
                ch.copy(pages = remainingPages, updatedAtMs = System.currentTimeMillis())
            } else {
                ch
            }
        }
        val nextActivePage = if (current.activePageId == pageId) {
            remainingPages.getOrNull(removedIdx.coerceAtMost(remainingPages.lastIndex.coerceAtLeast(0)))?.id
        } else {
            current.activePageId
        }
        val updated = current.copy(
            characters = nextChars,
            activePageId = nextActivePage,
            statusMessage = "Deleted \"${removed.title}\".",
        )
        saveLibraryInternal(updated)
        return updated
    }

    private fun saveLibraryInternal(library: CharacterSheetLibrary) {
        rootDir.mkdirs()
        val charArr = TableJsonArr()
        for (ch in library.characters) {
            val pagesArr = TableJsonArr()
            for (p in ch.pages) {
                pagesArr.add(
                    TableJsonObj()
                        .put("id", p.id)
                        .put("title", p.title)
                        .put("pngFileName", p.pngFileName)
                        .put("width", p.width)
                        .put("height", p.height)
                        .put("enhanceMode", p.enhanceMode.wireValue)
                        .put("aspectPreset", p.aspectPreset.name)
                        .put("quarterTurns", p.quarterTurns)
                        .put("createdAtMs", p.createdAtMs)
                        .put("inkFileName", p.inkFileName),
                )
            }
            charArr.add(
                TableJsonObj()
                    .put("id", ch.id)
                    .put("characterName", ch.characterName)
                    .put("subtitle", ch.subtitle)
                    .put("pages", pagesArr)
                    .put("updatedAtMs", ch.updatedAtMs),
            )
        }
        val root = TableJsonObj()
            .put("version", 1)
            .put("activeCharacterId", library.activeCharacterId)
            .put("activePageId", library.activePageId)
            .put("characters", charArr)

        writeBytesAtomic(metadataFile, root.toJsonString().toByteArray(Charsets.UTF_8))
    }

    private fun writeBytesAtomic(target: File, bytes: ByteArray) {
        target.parentFile?.mkdirs()
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (target.exists() && !tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        } else if (!target.exists() && !tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun newId(prefix: String): String =
        "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(12)}"

    private fun sanitizeId(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9_-]"), "_").ifBlank { "default" }

    private fun parseAspectPreset(raw: String?): AspectRatioPreset =
        AspectRatioPreset.entries.firstOrNull { it.name == raw } ?: AspectRatioPreset.LETTER_PORTRAIT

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
            return File(baseDir, "sheets")
        }
    }
}
