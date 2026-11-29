package com.iwankurnia.files.nav

import kotlinx.serialization.Serializable

/*
 * Every screen and its arguments. Locations travel as JSON strings: one Loc via Loc.encode(),
 * several via List<Loc>.encodeLocs() (see core.model.Loc). Owners in brackets.
 */

// Find (feature.home, feature.browse)
@Serializable data object HomeRoute
/** A folder listing. [loc] = encoded Loc; null = the phone's internal storage root. */
@Serializable data class BrowseRoute(val loc: String? = null)
/** A category from Home: kind = FileKind name (IMAGE, VIDEO, AUDIO, DOC, ARCHIVE, APK…), "DOCUMENTS" for all documents. */
@Serializable data class CategoryRoute(val kind: String)
@Serializable data object SearchRoute
/** Selection mode inside a folder; [preselect] = encoded locs already ticked. */
@Serializable data class SelectRoute(val loc: String, val preselect: String = "")
/** Pick a destination for copy or move. [locs] = encoded list. */
@Serializable data class MoveToRoute(val locs: String, val copy: Boolean)
@Serializable data class DetailsRoute(val loc: String)
@Serializable data object TrashRoute

// Vault (feature.vault)
@Serializable data object VaultRoute
/** Add files to the vault (unlocks first). [locs] = encoded list of local files. */
@Serializable data class VaultAddRoute(val locs: String)

// Clean up and settings (feature.clean, feature.settings)
@Serializable data object CleanRoute
@Serializable data object DuplicatesRoute
/** One rule's files: rule = LARGE, OLD_DOWNLOADS, USED_APKS, OLD_SCREENSHOTS, EMPTY_FOLDERS. */
@Serializable data class CleanListRoute(val rule: String)
@Serializable data object SettingsRoute

// Archives and viewers (feature.archive, feature.viewer)
/** Inside an archive. [inner] = folder path inside the archive ("" = top). */
@Serializable data class ArchiveRoute(val loc: String, val inner: String = "")
@Serializable data class CompressRoute(val locs: String)
@Serializable data class PdfRoute(val loc: String)
@Serializable data class TextRoute(val loc: String)
@Serializable data class AudioRoute(val loc: String)
@Serializable data class ApkRoute(val loc: String)
/** A photo, with the other photos in the same folder in its filmstrip. */
@Serializable data class PhotoRoute(val loc: String)
@Serializable data class VideoRoute(val loc: String)

// Network and Send to PC (feature.network)
@Serializable data object NetworkRoute
/** Add or edit a location. [editId] = saved id to edit; [host]/[kind] prefill from discovery. */
@Serializable data class AddLocationRoute(val editId: String? = null, val host: String? = null, val kind: String? = null, val name: String? = null)
@Serializable data object SendToPcRoute
