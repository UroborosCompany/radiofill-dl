import QtQuick
import QtQuick.Controls
import "../components"

// Страница альбома / исполнителя / плейлиста / своего плейлиста / «Любимые треки»
Flickable {
    id: page
    signal back()
    signal renameLocal(int pid, string name)
    contentHeight: col.height + 40
    clip: true
    boundsBehavior: Flickable.StopAtBounds
    ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

    readonly property var d: YT.detail
    readonly property string kind: d.kind || ""
    readonly property var tracks: d.tracks || []
    readonly property bool isArtist: kind === "artist"
    readonly property bool isLocal: kind === "local" || kind === "liked"
    readonly property bool isAlbum: kind === "album"
    readonly property bool playingThis: Player.isTrack && tracks.length > 0
                                        && tracks.some(function (t) { return t.videoId === Player.track.videoId })
    property int savedRev: 0
    readonly property bool saved: savedRev >= 0 && Playlists.playlistsModel.count >= 0 && (kind === "album" || kind === "playlist") && YT.detailSaved()

    Connections {
        target: YT
        function onDetailChanged() { page.savedRev++ }
        function onPageRequested() { page.contentY = 0 }
    }

    Column {
        id: col
        x: 26
        width: page.width - 52
        spacing: 24

        IconButton { icon: "back"; tip: qsTr("Назад"); onClicked: page.back() }

        // ---------- шапка ----------
        Item {
            width: parent.width
            height: Math.max(head.height, art.height)
            Cover {
                id: art
                width: 200; height: 200
                round: page.isArtist
                source: page.d.cover || page.d.thumb || ""
                fallbackIcon: page.kind === "liked" ? "heartFill" : page.isArtist ? "user" : page.isLocal ? "list" : "disc"
                gradient: page.kind === "liked" ? likedGrad : undefined
                Gradient {
                    id: likedGrad
                    GradientStop { position: 0; color: Theme.fill1 }
                    GradientStop { position: 1; color: Theme.fill2 }
                }
            }
            Column {
                id: head
                anchors { left: art.right; leftMargin: 26; right: parent.right; bottom: art.bottom }
                spacing: 8
                Text {
                    text: page.d.label || ({ album: qsTr("Альбом"), artist: qsTr("Исполнитель"), playlist: qsTr("Плейлист"), mood: qsTr("Подборка"),
                                             local: qsTr("Мой плейлист"), liked: qsTr("Плейлист") })[page.kind] || ""
                    color: Theme.text2
                    font.pixelSize: 12
                    font.weight: Font.DemiBold
                    font.capitalization: Font.AllUppercase
                    font.letterSpacing: 0.8
                }
                Text {
                    width: parent.width
                    text: page.d.title || (YT.detailLoading ? qsTr("Загрузка…") : "")
                    color: Theme.text
                    font.pixelSize: width > 600 && text.length < 28 ? 44 : 32
                    font.weight: Font.Black
                    wrapMode: Text.WordWrap
                    maximumLineCount: 2
                    elide: Text.ElideRight
                }
                Text {
                    width: parent.width
                    visible: text !== ""
                    text: page.d.subtitle || ""
                    color: Theme.text2
                    font.pixelSize: 13
                    elide: Text.ElideRight
                    textFormat: Text.PlainText
                }
                Text {
                    width: parent.width
                    visible: page.isArtist && text !== ""
                    text: page.d.description || ""
                    color: Theme.text2
                    font.pixelSize: 12
                    wrapMode: Text.WordWrap
                    maximumLineCount: 3
                    elide: Text.ElideRight
                    lineHeight: 1.15
                }
            }
        }

        // ---------- кнопки ----------
        Row {
            spacing: 14
            visible: !YT.detailLoading && !YT.detailError
            Rectangle {
                width: 52; height: 52; radius: 26
                anchors.verticalCenter: parent.verticalCenter
                visible: page.tracks.length > 0
                color: Theme.btn
                scale: bigPlay.pressed ? 0.95 : bigPlay.containsMouse ? 1.05 : 1
                Behavior on scale { NumberAnimation { duration: 100 } }
                Icon {
                    anchors.centerIn: parent
                    anchors.horizontalCenterOffset: page.playingThis && Player.isPlaying ? 0 : 2
                    name: page.playingThis && Player.isPlaying ? "pause" : "play"
                    size: 22
                    color: Theme.btnIcon
                }
                MouseArea {
                    id: bigPlay
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: page.playingThis ? Player.toggle() : YT.playDetail(false)
                }
                AppToolTip { visible: bigPlay.containsMouse; text: qsTr("Слушать") }
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                visible: page.tracks.length > 1
                icon: "shuffle"; iconSize: 22
                tip: qsTr("Перемешать и слушать")
                onClicked: YT.playDetail(true)
            }
            PillButton {
                anchors.verticalCenter: parent.verticalCenter
                visible: page.isArtist && !!(page.d.radioId || page.d.shuffleId)
                icon: "mix"
                text: qsTr("Радио исполнителя")
                onClicked: YT.playRadio(page.d.radioId || page.d.shuffleId, qsTr("Радио: ") + page.d.title)
            }
            PillButton {
                anchors.verticalCenter: parent.verticalCenter
                visible: (page.kind === "album" || page.kind === "playlist") && page.tracks.length > 0
                icon: page.saved ? "check" : "plus"
                text: page.saved ? qsTr("В моих плейлистах") : (page.kind === "album" ? qsTr("Сохранить альбом") : qsTr("Сохранить плейлист"))
                checked: page.saved
                onClicked: { YT.saveDetail(); page.savedRev++ }
            }
            PillButton {
                anchors.verticalCenter: parent.verticalCenter
                visible: page.tracks.length > 0
                icon: "playlistAdd"
                text: qsTr("В очередь")
                onClicked: Player.addToQueue(page.tracks)
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                visible: page.kind === "local"
                icon: "edit"
                tip: qsTr("Переименовать плейлист")
                onClicked: page.renameLocal(Number(page.d.localId), page.d.title)
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                visible: page.kind === "local"
                icon: "trash"
                tip: qsTr("Удалить плейлист")
                onClicked: { Playlists.deletePlaylist(Number(page.d.localId)); page.back() }
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                visible: !page.isLocal && page.kind !== "mood" && !!page.d.id
                icon: "external"
                tip: qsTr("Открыть на YouTube Music")
                onClicked: App.openUrl(page.isArtist ? "https://music.youtube.com/channel/" + page.d.id
                                       : page.isAlbum ? "https://music.youtube.com/browse/" + page.d.id
                                       : "https://music.youtube.com/playlist?list=" + page.d.id)
            }
        }

        // ---------- загрузка / ошибка ----------
        Item {
            width: parent.width
            height: 120
            visible: YT.detailLoading
            Spinner { anchors.centerIn: parent }
        }
        Column {
            width: parent.width
            visible: !!YT.detailError
            spacing: 14
            EmptyState {
                anchors.horizontalCenter: parent.horizontalCenter
                availableWidth: parent.width
                icon: "alert"
                title: qsTr("Не удалось открыть страницу")
                text: YT.detailError
            }
        }

        // ---------- треки ----------
        Column {
            width: parent.width
            visible: page.tracks.length > 0
            spacing: 2
            Text {
                visible: page.isArtist
                text: qsTr("Популярные треки")
                color: Theme.text
                font.pixelSize: 20
                font.weight: Font.Bold
                bottomPadding: 8
            }
            Repeater {
                model: page.tracks.length
                delegate: TrackRow {
                    required property int index
                    width: col.width
                    track: page.tracks[index]
                    number: index + 1
                    showCover: !page.isAlbum
                    showAlbum: !page.isAlbum
                    menuContext: page.kind === "local" ? { localId: Number(page.d.localId), rowId: page.tracks[index].rowId || 0, index: index }
                                 : page.kind === "liked" ? { liked: true } : ({})
                    onPlay: YT.playDetailAt(index)
                }
            }
        }

        EmptyState {
            anchors.horizontalCenter: parent.horizontalCenter
            visible: page.isLocal && page.tracks.length === 0
            availableWidth: col.width
            icon: page.kind === "liked" ? "heart" : "list"
            title: page.kind === "liked" ? qsTr("Здесь будут любимые треки") : qsTr("Плейлист пока пуст")
            text: page.kind === "liked" ? qsTr("Нажимайте ♡ рядом с треком или в плеере — и он появится здесь.")
                                        : qsTr("Добавляйте треки через меню «…» → «Добавить в плейлист».")
        }

        // ---------- разделы (у исполнителя: альбомы, синглы, похожие…) ----------
        Repeater {
            model: page.d.sections || []
            delegate: MediaShelf {
                required property var modelData
                width: col.width
                title: modelData.title
                items: modelData.items
                onOpenItem: (it) => YT.openItem(it)
                onPlayItem: (it, i) => YT.playFromList(modelData.items, i)
            }
        }
    }
}
