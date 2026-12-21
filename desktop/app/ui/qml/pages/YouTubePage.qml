import QtQuick
import QtQuick.Controls
import "../components"

// Главная YouTube Music: ссылка, недавние треки, настроения, чарты, подборки
Flickable {
    id: page
    contentHeight: col.height + 40
    clip: true
    boundsBehavior: Flickable.StopAtBounds
    ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

    onVisibleChanged: if (visible) { YT.loadHome(); Account.loadLibrary() }
    Connections {
        target: Account
        function onSignedInChanged(v) { if (v && page.visible) Account.loadLibrary() }
    }

    Column {
        id: col
        x: 26
        width: page.width - 52
        spacing: 28

        Row {
            spacing: 12
            topPadding: 4
            PageTitle { text: "YouTube Music" }
            Spinner { anchors.verticalCenter: parent.verticalCenter; visible: YT.homeLoading }
        }

        // вставка ссылки
        Rectangle {
            width: parent.width
            height: 64
            radius: 12
            gradient: Gradient {
                orientation: Gradient.Horizontal
                GradientStop { position: 0; color: Theme.cardHover }
                GradientStop { position: 1; color: Theme.card }
            }
            Icon { id: linkIcon; x: 20; anchors.verticalCenter: parent.verticalCenter; name: "link"; size: 20; color: Theme.text2 }
            Rectangle {
                anchors { left: linkIcon.right; leftMargin: 14; right: openBtn.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
                height: 38
                radius: 19
                color: Theme.input
                border.color: linkField.activeFocus ? Theme.text2 : Theme.line
                TextField {
                    id: linkField
                    anchors { fill: parent; leftMargin: 14; rightMargin: 14 }
                    placeholderText: qsTr("Вставьте ссылку youtube.com, youtu.be или music.youtube.com — трек, альбом или плейлист")
                    placeholderTextColor: Theme.text2
                    color: Theme.text
                    font.pixelSize: 13
                    selectByMouse: true
                    background: Item {}
                    onAccepted: openBtn.go()
                }
            }
            PillButton {
                id: openBtn
                anchors { right: parent.right; rightMargin: 16; verticalCenter: parent.verticalCenter }
                primary: true
                icon: "play"
                text: qsTr("Открыть")
                function go() {
                    if (YT.openLink(linkField.text)) linkField.text = ""
                    else App.toast(qsTr("Это не похоже на ссылку YouTube"))
                }
                onClicked: go()
            }
        }

        // ---------- аккаунт: «Моя медиатека» (этап 7.3) ----------
        Rectangle {
            width: parent.width
            height: 52
            radius: 12
            color: Theme.card
            visible: !Account.signedIn
            Icon { id: accIco; x: 18; anchors.verticalCenter: parent.verticalCenter; name: "user"; size: 18; color: Theme.text2 }
            Text {
                anchors { left: accIco.right; leftMargin: 12; right: accGo.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
                text: Account.busy ? (Account.status || qsTr("Вход…"))
                                   : qsTr("Войдите в аккаунт — здесь появятся ваши лайки, плейлисты, альбомы и личные рекомендации")
                color: Theme.text2; font.pixelSize: 13
                elide: Text.ElideRight
            }
            PillButton {
                id: accGo
                anchors { right: parent.right; rightMargin: 12; verticalCenter: parent.verticalCenter }
                text: Account.busy ? qsTr("Отмена") : qsTr("Войти")
                onClicked: Account.busy ? Account.cancelSignIn() : Account.signIn()
            }
        }

        Column {
            id: libCol
            objectName: "libraryColumn"
            width: parent.width
            spacing: 22
            visible: Account.signedIn
            readonly property var lib: Account.library
            readonly property var mine: (lib.liked ? [lib.liked] : []).concat(lib.playlists || [])
            Row {
                spacing: 12
                Cover { width: 30; height: 30; round: true; fallbackIcon: "user"; source: Account.photo
                        anchors.verticalCenter: parent.verticalCenter }
                Text { text: qsTr("Моя медиатека"); color: Theme.text; font.pixelSize: 20; font.weight: Font.Bold
                       anchors.verticalCenter: parent.verticalCenter }
                Spinner { anchors.verticalCenter: parent.verticalCenter; visible: Account.libraryLoading }
                IconButton { icon: "refresh"; tip: qsTr("Обновить медиатеку"); anchors.verticalCenter: parent.verticalCenter
                             visible: !Account.libraryLoading; onClicked: Account.reloadLibrary() }
            }
            Text {
                width: parent.width
                visible: Account.libraryError !== ""
                text: Account.libraryError
                color: Theme.text2; font.pixelSize: 13; wrapMode: Text.WordWrap
            }
            MediaShelf {
                objectName: "libPlaylists"
                width: parent.width
                title: qsTr("Плейлисты")
                items: libCol.mine
                onOpenItem: (it) => YT.openItem(it)
                onPlayItem: (it, i) => YT.playItem(it)
            }
            MediaShelf {
                width: parent.width
                title: qsTr("История YouTube Music")
                items: (libCol.lib.history || []).slice(0, 30)
                onOpenItem: (it) => YT.openItem(it)
                onPlayItem: (it, i) => YT.playFromList(libCol.lib.history.slice(0, 30), i)
            }
            MediaShelf {
                width: parent.width
                title: qsTr("Альбомы")
                items: libCol.lib.albums || []
                onOpenItem: (it) => YT.openItem(it)
                onPlayItem: (it, i) => YT.playItem(it)
            }
            MediaShelf {
                width: parent.width
                title: qsTr("Исполнители")
                items: libCol.lib.artists || []
                onOpenItem: (it) => YT.openItem(it)
                onPlayItem: (it, i) => YT.playItem(it)
            }
        }

        // недавно слушали
        Column {
            width: parent.width
            spacing: 8
            visible: YT.recentTracks.length > 0
            Text { text: qsTr("Недавно слушали"); color: Theme.text; font.pixelSize: 20; font.weight: Font.Bold; bottomPadding: 4 }
            Grid {
                id: recentGrid
                width: parent.width
                columns: width > 900 ? 3 : 2
                columnSpacing: 12
                Repeater {
                    model: Math.min(YT.recentTracks.length, recentGrid.columns * 2)
                    delegate: TrackRow {
                        required property int index
                        width: (recentGrid.width - recentGrid.columnSpacing * (recentGrid.columns - 1)) / recentGrid.columns
                        track: YT.recentTracks[index]
                        showAlbum: false
                        onPlay: YT.playFromList(YT.recentTracks, index)
                    }
                }
            }
        }

        // настроения и жанры
        Column {
            width: parent.width
            spacing: 12
            visible: YT.moods.length > 0
            Text { text: qsTr("Настроение и жанры"); color: Theme.text; font.pixelSize: 20; font.weight: Font.Bold }
            Flow {
                width: parent.width
                spacing: 8
                Repeater {
                    model: Math.min(YT.moods.length, 24)
                    PillButton {
                        required property int index
                        text: YT.moods[index].title
                        onClicked: YT.open("mood", YT.moods[index].params, YT.moods[index].title)
                    }
                }
            }
        }

        Repeater {
            model: YT.homeShelves
            delegate: MediaShelf {
                required property var modelData
                width: col.width
                title: modelData.title
                items: modelData.items
                onOpenItem: (it) => YT.openItem(it)
                onPlayItem: (it, i) => YT.playFromList(modelData.items, i)
            }
        }

        MediaShelf {
            width: parent.width
            title: qsTr("Чарты") + (YT.charts.country && YT.charts.country !== "ZZ" ? " · " + YT.charts.country : "")
            items: YT.charts.playlists || []
            onOpenItem: (it) => YT.openItem(it)
            onPlayItem: (it, i) => YT.playItem(it)
        }
        MediaShelf {
            width: parent.width
            title: qsTr("Популярные исполнители")
            items: YT.charts.artists || []
            onOpenItem: (it) => YT.openItem(it)
        }

        Item {
            width: parent.width
            height: 180
            visible: !YT.homeLoading && YT.homeShelves.length === 0
            EmptyState {
                anchors.centerIn: parent
                availableWidth: parent.width
                icon: YT.homeError ? "wifiOff" : "yt"
                title: YT.homeError ? qsTr("Не удалось загрузить подборки") : qsTr("Подборки загружаются…")
                text: YT.homeError ? YT.homeError : qsTr("Пока можно воспользоваться поиском сверху или вставить ссылку.")
            }
        }
        Item {
            width: parent.width
            height: 40
            visible: !YT.homeLoading && !!YT.homeError
            PillButton { anchors.centerIn: parent; icon: "refresh"; text: qsTr("Попробовать ещё раз"); onClicked: YT.reloadHome() }
        }
    }
}
