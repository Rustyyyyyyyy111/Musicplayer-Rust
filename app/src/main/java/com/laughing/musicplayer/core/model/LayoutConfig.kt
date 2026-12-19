package com.laughing.musicplayer.core.model

import androidx.compose.runtime.Immutable
import org.json.JSONArray
import org.json.JSONObject

enum class HomeSection(val labelVi: String, val subtitleVi: String) {
    AI_SMART_MIX("Mix Cá Nhân AI", "Thẻ gợi ý nhạc thông minh nổi bật"),
    RECENTLY_PLAYED("Nghe gần đây / Khám phá", "Danh sách bài hát vừa nghe hoặc gợi ý từ thư viện"),
    QUICK_PLAYLISTS("Playlist nhanh", "Hàng cuộn ngang các playlist của bạn")
}

enum class NavTab(val labelVi: String, val mandatory: Boolean) {
    LISTEN_NOW("Nghe nhạc", mandatory = true),
    LIBRARY("Thư viện", mandatory = true),
    SEARCH("Tìm kiếm", mandatory = false),
    SETTINGS("Cài đặt", mandatory = true)
}

enum class NowPlayingAction(val labelVi: String) {
    LYRICS("Lời bài hát"),
    EQUALIZER("EQ"),
    CAST("Cast / Loa"),
    DOWNLOAD("Tải về"),
    QUEUE("Hàng đợi")
}

enum class ListDensity(val labelVi: String) {
    COMFORTABLE("Thoải mái"),
    COMPACT("Gọn nhẹ")
}

enum class DisplayStyle(val labelVi: String) {
    LIST("Danh sách"),
    GRID("Lưới")
}

@Immutable
data class AppLayoutConfig(
    val homeSectionOrder: List<HomeSection> = HomeSection.entries,
    val hiddenHomeSections: Set<HomeSection> = emptySet(),
    val libraryCategoryOrder: List<LibraryCategory> = LibraryCategory.entries,
    val hiddenLibraryCategories: Set<LibraryCategory> = emptySet(),
    val navTabOrder: List<NavTab> = NavTab.entries,
    val hiddenNavTabs: Set<NavTab> = emptySet(),
    val hiddenNowPlayingActions: Set<NowPlayingAction> = emptySet(),
    val listDensity: ListDensity = ListDensity.COMFORTABLE,
    val displayStyle: DisplayStyle = DisplayStyle.LIST
) {
    val visibleHomeSections: List<HomeSection>
        get() = homeSectionOrder.filter { it !in hiddenHomeSections }

    val visibleLibraryCategories: List<LibraryCategory>
        get() = libraryCategoryOrder.filter { it !in hiddenLibraryCategories }

    val visibleNavTabs: List<NavTab>
        get() = navTabOrder.filter { it.mandatory || it !in hiddenNavTabs }

    fun isNowPlayingActionVisible(action: NowPlayingAction): Boolean = action !in hiddenNowPlayingActions

    val isCompactDensity: Boolean
        get() = listDensity == ListDensity.COMPACT

    fun sanitized(): AppLayoutConfig {
        val safeHomeOrder = normalizeEnumOrder(homeSectionOrder, HomeSection.entries)
        val safeHiddenHome = hiddenHomeSections.intersect(HomeSection.entries.toSet())
        val safeLibOrder = normalizeEnumOrder(libraryCategoryOrder, LibraryCategory.entries)
        // Always keep at least ALL_SONGS visible in Library so users aren't locked out
        val safeHiddenLib = hiddenLibraryCategories
            .intersect(LibraryCategory.entries.toSet())
            .minus(LibraryCategory.ALL_SONGS)
        val safeNavOrder = normalizeEnumOrder(navTabOrder, NavTab.entries)
        // Mandatory tabs (Listen Now, Library, Settings) can never be hidden
        val safeHiddenNav = hiddenNavTabs
            .intersect(NavTab.entries.toSet())
            .filterNot { it.mandatory }
            .toSet()
        val safeHiddenNp = hiddenNowPlayingActions.intersect(NowPlayingAction.entries.toSet())

        return copy(
            homeSectionOrder = safeHomeOrder,
            hiddenHomeSections = safeHiddenHome,
            libraryCategoryOrder = safeLibOrder,
            hiddenLibraryCategories = safeHiddenLib,
            navTabOrder = safeNavOrder,
            hiddenNavTabs = safeHiddenNav,
            hiddenNowPlayingActions = safeHiddenNp
        )
    }

    fun toJsonString(): String {
        val safe = sanitized()
        return JSONObject().apply {
            put("homeOrder", JSONArray(safe.homeSectionOrder.map { it.name }))
            put("homeHidden", JSONArray(safe.hiddenHomeSections.map { it.name }))
            put("libOrder", JSONArray(safe.libraryCategoryOrder.map { it.name }))
            put("libHidden", JSONArray(safe.hiddenLibraryCategories.map { it.name }))
            put("navOrder", JSONArray(safe.navTabOrder.map { it.name }))
            put("navHidden", JSONArray(safe.hiddenNavTabs.map { it.name }))
            put("npHidden", JSONArray(safe.hiddenNowPlayingActions.map { it.name }))
            put("density", safe.listDensity.name)
            put("display", safe.displayStyle.name)
        }.toString()
    }

    companion object {
        val DEFAULT = AppLayoutConfig()

        fun fromJsonString(raw: String?): AppLayoutConfig {
            if (raw.isNullOrBlank()) return DEFAULT
            return runCatching {
                val obj = JSONObject(raw)
                AppLayoutConfig(
                    homeSectionOrder = parseEnumList(obj.optJSONArray("homeOrder"), HomeSection.entries),
                    hiddenHomeSections = parseEnumList(obj.optJSONArray("homeHidden"), HomeSection.entries).toSet(),
                    libraryCategoryOrder = parseEnumList(obj.optJSONArray("libOrder"), LibraryCategory.entries),
                    hiddenLibraryCategories = parseEnumList(obj.optJSONArray("libHidden"), LibraryCategory.entries).toSet(),
                    navTabOrder = parseEnumList(obj.optJSONArray("navOrder"), NavTab.entries),
                    hiddenNavTabs = parseEnumList(obj.optJSONArray("navHidden"), NavTab.entries).toSet(),
                    hiddenNowPlayingActions = parseEnumList(obj.optJSONArray("npHidden"), NowPlayingAction.entries).toSet(),
                    listDensity = obj.optString("density").let { name ->
                        ListDensity.entries.firstOrNull { it.name == name } ?: ListDensity.COMFORTABLE
                    },
                    displayStyle = obj.optString("display").let { name ->
                        DisplayStyle.entries.firstOrNull { it.name == name } ?: DisplayStyle.LIST
                    }
                ).sanitized()
            }.getOrDefault(DEFAULT)
        }

        fun <T> moveItem(list: List<T>, fromIndex: Int, toIndex: Int): List<T> {
            if (fromIndex !in list.indices || toIndex !in list.indices || fromIndex == toIndex) {
                return list
            }
            val mutable = list.toMutableList()
            val item = mutable.removeAt(fromIndex)
            mutable.add(toIndex, item)
            return mutable
        }

        private fun <T : Enum<T>> normalizeEnumOrder(raw: List<T>, all: List<T>): List<T> {
            val seen = LinkedHashSet<T>()
            raw.forEach { seen.add(it) }
            all.forEach { seen.add(it) }
            return seen.toList()
        }

        private fun <T : Enum<T>> parseEnumList(array: JSONArray?, all: List<T>): List<T> {
            if (array == null) return emptyList()
            val byName = all.associateBy { it.name }
            return buildList {
                for (i in 0 until array.length()) {
                    val value = byName[array.optString(i)]
                    if (value != null) add(value)
                }
            }
        }
    }
}
