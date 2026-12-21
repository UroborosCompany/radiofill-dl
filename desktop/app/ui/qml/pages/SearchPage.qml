import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import "../components"

// Поиск: YouTube Music (треки, альбомы, исполнители, плейлисты), обычный YouTube (видео) и радиостанции
Item {
    id: page
    signal searchFor(string text)
    property string tab: "all"
    property string pendingText: ""           // текст в строке поиска (для распознавания ссылок)
    readonly property bool isLink: pendingText !== "" && YT.isLink(pendingText)
    readonly property string q: YT.query || Radio.lastQuery
    readonly property var res: YT.results
    readonly property var vids: YT.videoResults

    readonly property var genres: [
        "pop", "rock", "jazz", "classical", "electronic", "dance", "chillout", "lounge",
        "hip-hop", "80s", "90s", "news", "talk", "metal", "ambient", "russian", "deutsch", "oldies"
    ]

    function setTab(t) {
        tab = t
        YT.loadScope(["tracks", "albums", "artists", "playlists", "videos"].indexOf(t) >= 0 ? t : "")
    }

    Column {
        id: head
        x: 26
        width: page.width - 52
        spacing: 14
        Row {
            spacing: 12
            PageTitle {
                text: page.q ? qsTr("Результаты: «%1»").arg(page.q) : qsTr("Поиск")
                width: Math.min(implicitWidth, head.width - 60)
                elide: Text.ElideRight
            }
            Spinner { anchors.verticalCenter: parent.verticalCenter; visible: YT.searching || Radio.searching || YT.scopeLoading || YT.videosLoading }
        }

        // распознана ссылка YouTube
        Rectangle {
            visible: page.isLink
            width: parent.width
            height: 56
            radius: 12
            color: Theme.card
            border.color: Theme.line
            Icon { id: li; x: 16; anchors.verticalCenter: parent.verticalCenter; name: "link"; size: 20; color: Theme.text }
            Text {
                anchors { left: li.right; leftMargin: 12; right: openLinkBtn.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
                text: qsTr("Это ссылка YouTube. Нажмите Enter или «Открыть», чтобы слушать.")
                color: Theme.text
                font.pixelSize: 13
                elide: Text.ElideRight
            }
            PillButton {
                id: openLinkBtn
                anchors { right: parent.right; rightMargin: 12; verticalCenter: parent.verticalCenter }
                primary: true
                icon: "play"
                text: qsTr("Открыть")
                onClicked: YT.openLink(page.pendingText)
            }
        }

        Segmented {
            visible: page.q !== "" && !page.isLink
            value: page.tab
            options: [
                { value: "all", label: qsTr("Всё") }, { value: "tracks", label: qsTr("Треки") }, { value: "albums", label: qsTr("Альбомы") },
                { value: "artists", label: qsTr("Исполнители") }, { value: "playlists", label: qsTr("Плейлисты") },
                { value: "videos", label: qsTr("Видео YouTube") },
                { value: "radio", label: qsTr("Радиостанции") + (Radio.searchModel.count ? " · " + Radio.searchModel.count : "") }
            ]
            onPicked: (v) => page.setTab(v)
        }

        // пустой запрос: подсказки
        Text {
            visible: !page.q && !page.isLink
            text: qsTr("Ищите треки, альбомы и исполнителей YouTube Music, видео YouTube (каверы, концерты, эфиры) ")
                  + qsTr("или радиостанции — в строке поиска сверху. ")
                  + qsTr("Можно вставить ссылку youtube.com / youtu.be / music.youtube.com. Жанры радио:")
            color: Theme.text2
            font.pixelSize: 13
            width: parent.width
            wrapMode: Text.WordWrap
        }
        Flow {
            visible: !page.q && !page.isLink
            width: parent.width
            spacing: 8
            Repeater {
                model: page.genres
                PillButton {
                    required property string modelData
                    text: modelData
                    onClicked: { page.tab = "radio"; page.searchFor(modelData) }
                }
            }
        }
    }

    StackLayout {
        anchors { left: parent.left; right: parent.right; top: head.bottom; bottom: parent.bottom; topMargin: 16 }
        visible: page.q !== "" && !page.isLink
        currentIndex: page.tab === "all" ? 0 : page.tab === "tracks" ? 1 : page.tab === "radio" ? 3
                      : page.tab === "videos" ? 4 : 2

        // ---------- «Всё» ----------
        Flickable {
            contentHeight: allCol.height + 30
            clip: true
            boundsBehavior: Flickable.StopAtBounds
            ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }
            Column {
                id: allCol
                x: 26
                width: parent.width - 52
                spacing: 26

                // YouTube Music не ответил / не установлен компонент
                Rectangle {
                    id: errBox
                    visible: !!YT.searchError
                    width: parent.width
                    height: errCol.height + 28
                    radius: 12
                    color: Theme.card
                    border.color: Theme.line
                    Icon { id: errIcon; x: 16; y: 16; name: "alert"; size: 20; color: Theme.red }
                    Column {
                        id: errCol
                        anchors { left: errIcon.right; leftMargin: 12; right: errBtn.left; rightMargin: 14; top: parent.top; topMargin: 14 }
                        spacing: 4
                        Text {
                            width: parent.width
                            text: YT.searchNeedsDeps ? qsTr("Поиск YouTube Music недоступен") : qsTr("YouTube Music: ошибка поиска")
                            color: Theme.text
                            font.pixelSize: 14
                            font.weight: Font.DemiBold
                        }
                        Text {
                            width: parent.width
                            wrapMode: Text.WordWrap
                            text: YT.updating ? (YT.updateStatus || qsTr("Установка…"))
                                  : YT.searchError + (page.vids.length ? qsTr(" Ниже — результаты с обычного YouTube.") : "")
                            color: Theme.text2
                            font.pixelSize: 13
                        }
                    }
                    PillButton {
                        id: errBtn
                        anchors { right: parent.right; rightMargin: 14; verticalCenter: parent.verticalCenter }
                        primary: YT.searchNeedsDeps
                        enabled: !YT.updating
                        icon: YT.searchNeedsDeps ? "download" : "refresh"
                        text: YT.updating ? qsTr("Установка…") : (YT.searchNeedsDeps ? qsTr("Установить компоненты") : qsTr("Повторить"))
                        onClicked: YT.searchNeedsDeps ? YT.updateComponents() : YT.retrySearch()
                    }
                }

                // лучший результат + треки
                Row {
                    width: parent.width
                    spacing: 20
                    visible: !!page.res.top || (page.res.tracks || []).length > 0
                    Column {
                        id: topCol
                        visible: !!page.res.top
                        width: visible ? Math.min(360, parent.width * 0.4) : 0
                        spacing: 12
                        Text { text: qsTr("Лучший результат"); color: Theme.text; font.pixelSize: 20; font.weight: Font.Bold }
                        Rectangle {
                            width: parent.width
                            height: 230
                            radius: 10
                            color: topHov.hovered ? Theme.cardHover : Theme.card
                            readonly property var it: page.res.top || ({})
                            HoverHandler { id: topHov }
                            Cover {
                                id: topArt
                                x: 20; y: 20
                                width: 100; height: 100
                                round: parent.it.kind === "artist"
                                source: parent.it.cover || parent.it.thumb || ""
                                fallbackIcon: parent.it.kind === "artist" ? "user" : "note"
                            }
                            Text {
                                id: topTitle
                                anchors { left: parent.left; right: parent.right; top: topArt.bottom; margins: 20; topMargin: 16 }
                                text: parent.it.title || ""
                                color: Theme.text
                                font.pixelSize: 26
                                font.weight: Font.Bold
                                elide: Text.ElideRight
                            }
                            Text {
                                anchors { left: parent.left; right: parent.right; top: topTitle.bottom; leftMargin: 20; rightMargin: 20; topMargin: 4 }
                                readonly property string kindName: ({ track: qsTr("Трек"), album: qsTr("Альбом"), artist: qsTr("Исполнитель"), playlist: qsTr("Плейлист") })[parent.it.kind] || ""
                                readonly property string extra: parent.it.artist || parent.it.subtitle || ""
                                text: extra.indexOf(kindName) === 0 ? extra : (extra ? kindName + " · " + extra : kindName)
                                color: Theme.text2
                                font.pixelSize: 13
                                elide: Text.ElideRight
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                acceptedButtons: Qt.LeftButton | Qt.RightButton
                                onClicked: (m) => {
                                    var it = page.res.top
                                    if (m.button === Qt.RightButton) { it.kind === "track" ? App.trackMenu(it, {}) : App.mediaMenu(it) }
                                    else YT.openItem(it)
                                }
                            }
                            PlayFab {
                                anchors { right: parent.right; bottom: parent.bottom; margins: 16 }
                                shown: topHov.hovered
                                onClicked: YT.playItem(page.res.top)
                            }
                        }
                    }
                    Column {
                        width: parent.width - (topCol.visible ? topCol.width + parent.spacing : 0)
                        spacing: 0
                        Text { text: qsTr("Треки"); color: Theme.text; font.pixelSize: 20; font.weight: Font.Bold; bottomPadding: 12 }
                        Repeater {
                            model: Math.min((page.res.tracks || []).length, 4)
                            delegate: TrackRow {
                                required property int index
                                width: parent.width
                                track: page.res.tracks[index]
                                showAlbum: false
                                onPlay: YT.playFromList(page.res.tracks, index)
                            }
                        }
                        Text {
                            visible: (page.res.tracks || []).length > 4
                            text: qsTr("Все треки →")
                            color: tracksMore.containsMouse ? Theme.text : Theme.text2
                            font.pixelSize: 13
                            font.weight: Font.DemiBold
                            topPadding: 6
                            leftPadding: 8
                            MouseArea { id: tracksMore; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor; onClicked: page.setTab("tracks") }
                        }
                    }
                }

                // видео с обычного YouTube
                Column {
                    width: parent.width
                    spacing: 0
                    visible: page.vids.length > 0
                    Item {
                        width: parent.width
                        height: 40
                        Text { text: qsTr("Видео YouTube"); color: Theme.text; font.pixelSize: 20; font.weight: Font.Bold }
                        Text {
                            anchors.right: parent.right
                            anchors.top: parent.top
                            anchors.topMargin: 6
                            text: qsTr("Все видео →")
                            color: vidsMore.containsMouse ? Theme.text : Theme.text2
                            font.pixelSize: 13
                            font.weight: Font.DemiBold
                            MouseArea { id: vidsMore; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor; onClicked: page.setTab("videos") }
                        }
                    }
                    Grid {
                        id: vidGrid
                        width: parent.width
                        columns: width > 900 ? 2 : 1
                        columnSpacing: 12
                        Repeater {
                            model: Math.min(page.vids.length, vidGrid.columns * 2)
                            delegate: VideoRow {
                                required property int index
                                width: (vidGrid.width - (vidGrid.columns - 1) * vidGrid.columnSpacing) / vidGrid.columns
                                compact: true
                                track: page.vids[index]
                                onPlay: YT.playFromList(page.vids, index)
                            }
                        }
                    }
                }

                MediaShelf { width: parent.width; title: qsTr("Исполнители"); items: page.res.artists || []; onOpenItem: (it) => YT.openItem(it) }
                MediaShelf { width: parent.width; title: qsTr("Альбомы"); items: page.res.albums || []; onOpenItem: (it) => YT.openItem(it); onPlayItem: (it) => YT.playItem(it) }
                MediaShelf { width: parent.width; title: qsTr("Плейлисты"); items: page.res.playlists || []; onOpenItem: (it) => YT.openItem(it); onPlayItem: (it) => YT.playItem(it) }
                Shelf {
                    width: parent.width
                    title: qsTr("Радиостанции")
                    stationModel: Radio.searchModel
                    moreText: qsTr("Все станции")
                    showMore: true
                    onMoreClicked: page.setTab("radio")
                }
                EmptyState {
                    anchors.horizontalCenter: parent.horizontalCenter
                    availableWidth: parent.width
                    visible: !YT.searching && !Radio.searching && !YT.videosLoading && !YT.searchError && !page.res.top
                             && (page.res.tracks || []).length === 0 && (page.res.albums || []).length === 0
                             && page.vids.length === 0 && Radio.searchModel.count === 0
                    icon: "search"
                    title: qsTr("Ничего не найдено")
                    text: qsTr("Попробуйте другое написание, имя исполнителя или название альбома.")
                }
            }
        }

        // ---------- «Треки» ----------
        ListView {
            id: trackList
            clip: true
            leftMargin: 26
            rightMargin: 26
            bottomMargin: 20
            boundsBehavior: Flickable.StopAtBounds
            ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }
            model: page.tab === "tracks" ? YT.scopeItems.length : 0
            delegate: TrackRow {
                required property int index
                width: trackList.width - 52
                track: YT.scopeItems[index]
                number: index + 1
                onPlay: YT.playFromList(YT.scopeItems, index)
            }
            Spinner { anchors.centerIn: parent; visible: YT.scopeLoading }
        }

        // ---------- «Альбомы» / «Исполнители» / «Плейлисты» ----------
        GridView {
            id: mediaGrid
            clip: true
            leftMargin: 26 - 8
            rightMargin: 26 - 8
            bottomMargin: 20
            readonly property real avail: width - leftMargin - rightMargin
            readonly property int columns: Math.max(1, Math.floor(avail / (168 + 16)))
            cellWidth: Math.floor(avail / columns)
            cellHeight: cellWidth + 50
            boundsBehavior: Flickable.StopAtBounds
            ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }
            model: ["albums", "artists", "playlists"].indexOf(page.tab) >= 0 ? YT.scopeItems.length : 0
            delegate: Item {
                required property int index
                width: mediaGrid.cellWidth
                height: mediaGrid.cellHeight
                MediaCard {
                    anchors.fill: parent
                    anchors.margins: 8
                    item: YT.scopeItems[index]
                    onOpen: YT.openItem(item)
                    onPlay: YT.playItem(item)
                }
            }
            Spinner { anchors.centerIn: parent; visible: YT.scopeLoading }
        }

        // ---------- «Радиостанции» ----------
        Item {
            StationGrid {
                anchors.fill: parent
                stationModel: Radio.searchModel
            }
            EmptyState {
                anchors.centerIn: parent
                visible: Radio.lastQuery !== "" && !Radio.searching && Radio.searchModel.count === 0
                icon: "search"
                title: qsTr("Станций не найдено")
                text: qsTr("Попробуйте другое написание или поищите по жанру, например «jazz» или «news».")
            }
        }

        // ---------- «Видео YouTube» ----------
        ListView {
            id: videoList
            clip: true
            leftMargin: 26
            rightMargin: 26
            bottomMargin: 20
            spacing: 2
            boundsBehavior: Flickable.StopAtBounds
            ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }
            model: page.tab === "videos" ? YT.scopeItems.length : 0
            header: Text {
                width: videoList.width - 52
                text: qsTr("Обычный YouTube: каверы, концерты, прямые эфиры, редкие записи. Играет только звук.")
                color: Theme.text2
                font.pixelSize: 12
                bottomPadding: 10
            }
            delegate: VideoRow {
                required property int index
                width: videoList.width - 52
                track: YT.scopeItems[index]
                onPlay: YT.playFromList(YT.scopeItems, index)
            }
            Spinner { anchors.centerIn: parent; visible: YT.scopeLoading }
            EmptyState {
                anchors.centerIn: parent
                availableWidth: parent.width - 52
                visible: page.tab === "videos" && !YT.scopeLoading && YT.scopeItems.length === 0
                icon: "video"
                title: YT.videosError ? qsTr("Поиск видео не удался") : qsTr("Видео не найдено")
                text: YT.videosError || qsTr("Попробуйте другое написание или добавьте имя исполнителя.")
            }
        }
    }
}
