import QtQuick
import QtQuick.Controls
import "../components"

Item {
    id: page
    property var filters: ({ kind: "top", country: "", tag: "", language: "", codec: "", bitrateMin: 0 })
    property bool loaded: false

    readonly property var kinds: [
        { value: "top", label: qsTr("Лучшие") },
        { value: "popular", label: qsTr("Популярные") },
        { value: "trending", label: qsTr("В тренде") },
        { value: "listening", label: qsTr("Сейчас слушают") },
        { value: "new", label: qsTr("Новые") },
        { value: "bitrate", label: qsTr("Высокое качество") },
        { value: "random", label: qsTr("Случайные") },
        { value: "name", label: qsTr("А–Я") }
    ]
    readonly property var bitrates: [
        { value: "64", label: qsTr("от 64 кбит/с"), count: 0 },
        { value: "128", label: qsTr("от 128 кбит/с"), count: 0 },
        { value: "192", label: qsTr("от 192 кбит/с"), count: 0 },
        { value: "256", label: qsTr("от 256 кбит/с"), count: 0 },
        { value: "320", label: qsTr("от 320 кбит/с"), count: 0 }
    ]

    function apply(changes) {
        var f = Object.assign({}, filters)
        for (var k in changes) f[k] = changes[k]
        filters = f
        Radio.browse(filters)
        loaded = true
    }
    function ensureLoaded() {
        Radio.loadFilters()
        if (!loaded) apply({})
    }
    readonly property bool hasFilters: filters.country || filters.tag || filters.language || filters.codec || filters.bitrateMin

    Column {
        id: head
        x: 26
        width: page.width - 52
        spacing: 14
        Row {
            spacing: 12
            PageTitle { text: qsTr("Радио") }
            Spinner { anchors.verticalCenter: parent.verticalCenter; visible: Radio.browsing }
        }
        Segmented {
            options: page.kinds
            value: page.filters.kind
            onPicked: (v) => page.apply({ kind: v })
        }
        Flow {
            width: parent.width
            spacing: 8
            FilterSelect {
                label: qsTr("Страна"); allText: qsTr("Все страны")
                options: Radio.countries
                value: page.filters.country
                onPicked: (v) => page.apply({ country: v })
            }
            FilterSelect {
                label: qsTr("Жанр"); allText: qsTr("Все жанры")
                options: Radio.tags
                value: page.filters.tag
                onPicked: (v) => page.apply({ tag: v })
            }
            FilterSelect {
                label: qsTr("Язык"); allText: qsTr("Все языки")
                options: Radio.languages
                value: page.filters.language
                onPicked: (v) => page.apply({ language: v })
            }
            FilterSelect {
                label: qsTr("Формат"); allText: qsTr("Любой")
                options: Radio.codecs
                value: page.filters.codec
                onPicked: (v) => page.apply({ codec: v })
            }
            FilterSelect {
                label: qsTr("Качество"); allText: qsTr("Любое")
                options: page.bitrates
                value: page.filters.bitrateMin ? String(page.filters.bitrateMin) : ""
                onPicked: (v) => page.apply({ bitrateMin: v ? parseInt(v) : 0 })
            }
            PillButton {
                visible: page.hasFilters
                icon: "close"
                text: qsTr("Сбросить")
                onClicked: page.apply({ country: "", tag: "", language: "", codec: "", bitrateMin: 0 })
            }
            PillButton {
                visible: page.filters.kind === "random"
                icon: "shuffle"
                text: qsTr("Ещё")
                onClicked: page.apply({})
            }
        }
    }

    StationGrid {
        anchors { left: parent.left; right: parent.right; top: head.bottom; bottom: parent.bottom; topMargin: 10 }
        stationModel: Radio.browseModel
        canLoadMore: Radio.browseHasMore
        loading: Radio.browsing
        onLoadMoreRequested: Radio.loadMore()
    }
    Spinner { anchors.centerIn: parent; visible: Radio.browsing && Radio.browseModel.count === 0; size: 30 }
    EmptyState {
        anchors.centerIn: parent
        visible: page.loaded && !Radio.browsing && Radio.browseModel.count === 0
        icon: "radio"
        title: qsTr("Станций не найдено")
        text: qsTr("Ослабьте фильтры или нажмите «Сбросить».")
    }
}
