package app.grainwave.livetv.tv

/** Where focus lands when the guide is shown again: the control the viewer left it from. */
internal sealed interface GuideReturnTarget {
    /** The channel the viewer was on, else the cell the guide last had focus on. */
    data object Channel : GuideReturnTarget

    /** The group rail's "Edit groups" action. */
    data object EditGroups : GuideReturnTarget

    data object SearchButton : GuideReturnTarget

    data object SettingsButton : GuideReturnTarget

    data class Tab(val section: LiveTvSection) : GuideReturnTarget
}
