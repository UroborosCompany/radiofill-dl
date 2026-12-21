import QtQuick
import QtQuick.Controls

// Левая панель: логотип, навигация, библиотека и быстрый список «Мои станции»
Rectangle {
    id: side
    color: Theme.panel
    property string page: "home"
    signal navigate(string page)
    signal openStage(string what, int stage)

    Column {
        id: top
        anchors { left: parent.left; right: parent.right; top: parent.top; margins: 14; topMargin: 18 }
        spacing: 2

        // логотип + переключатель темы
        Item {
            width: parent.width
            height: 30
            Rectangle {
                id: logo
                width: 30; height: 30; radius: 8
                gradient: Gradient {
                    orientation: Gradient.Horizontal
                    GradientStop { position: 0; color: Theme.fill1 }
                    GradientStop { position: 1; color: Theme.fill2 }
                }
                Icon { anchors.centerIn: parent; name: "logo"; size: 20; color: Theme.btnIcon }
            }
            Text {
                anchors { left: logo.right; leftMargin: 9; verticalCenter: parent.verticalCenter }
                text: "RadioFill DL"
                color: Theme.text
                font.pixelSize: 17
                font.weight: Font.Bold
            }
            IconButton {
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                icon: Theme.isDark ? "sun" : "moon"
                tip: Theme.isDark ? qsTr("Светлая тема «Платина»") : qsTr("Тёмная тема «Графит»")
                onClicked: Theme.toggle()
            }
        }
        Item { width: 1; height: 20 }

        NavItem { width: parent.width; icon: "home"; text: qsTr("Главная"); current: side.page === "home"; onClicked: side.navigate("home") }
        NavItem { width: parent.width; icon: "search"; text: qsTr("Поиск"); current: side.page === "search"; onClicked: side.navigate("search") }
        NavItem { width: parent.width; icon: "radio"; text: qsTr("Радио"); current: side.page === "browse"; onClicked: side.navigate("browse") }
        NavItem { width: parent.width; icon: "yt"; text: "YouTube Music"; current: side.page === "youtube"; onClicked: side.navigate("youtube") }
        NavItem {
            width: parent.width; icon: "recdisk"; text: qsTr("Записи"); current: side.page === "recordings"
            badge: Rec.activeCount > 0 ? "● " + Rec.activeCount : ""
            badgeColor: Rec.activeCount > 0 ? Theme.red : "transparent"
            onClicked: side.navigate("recordings")
        }

        Text {
            text: qsTr("БИБЛИОТЕКА")
            color: Theme.text2
            font.pixelSize: 11
            font.letterSpacing: 0.9
            topPadding: 20
            bottomPadding: 8
            leftPadding: 10
        }
        NavItem {
            width: parent.width; icon: "heart"; text: qsTr("Мои станции"); current: side.page === "favorites"
            badge: Library.favoritesModel.count > 0 ? String(Library.favoritesModel.count) : ""
            onClicked: side.navigate("favorites")
        }
        NavItem {
            width: parent.width; icon: "list"; text: qsTr("Плейлисты"); current: side.page === "playlists"
            badge: Playlists.playlistsModel.count + (Playlists.likedCount > 0 ? 1 : 0) > 0
                   ? String(Playlists.playlistsModel.count + (Playlists.likedCount > 0 ? 1 : 0)) : ""
            onClicked: side.navigate("playlists")
        }
        NavItem {
            width: parent.width; icon: "star"; text: qsTr("Услышано на радио"); current: side.page === "heard"
            badge: Heard.count > 0 ? String(Heard.count) : ""
            onClicked: side.navigate("heard")
        }
        NavItem { width: parent.width; icon: "clock"; text: qsTr("История"); current: side.page === "history"; onClicked: side.navigate("history") }
    }

    // быстрый список «Мои станции»
    ListView {
        id: favList
        anchors { left: parent.left; right: parent.right; top: top.bottom; bottom: bottomBox.top; leftMargin: 8; rightMargin: 8; topMargin: 12 }
        clip: true
        model: Library.favoritesModel
        boundsBehavior: Flickable.StopAtBounds
        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }
        Rectangle { anchors.top: parent.top; width: parent.width; height: 1; color: Theme.line; visible: favList.count > 0 }
        topMargin: 8
        delegate: Rectangle {
            required property int index
            required property var model
            readonly property bool cur: !Player.isTrack && model.uuid === Player.station.uuid
            width: favList.width - 6
            height: 48
            radius: 8
            color: a.containsMouse ? Theme.hl : "transparent"
            StationArt {
                id: art
                x: 6
                width: 36; height: 36; radius: 6
                anchors.verticalCenter: parent.verticalCenter
                name: model.name
                favicon: model.favicon
            }
            Column {
                anchors { left: art.right; leftMargin: 10; right: eq.left; rightMargin: 6; verticalCenter: parent.verticalCenter }
                Text {
                    width: parent.width
                    text: model.name
                    font.pixelSize: 13
                    font.weight: parent.parent.cur ? Font.DemiBold : Font.Normal
                    color: Theme.text
                    elide: Text.ElideRight
                }
                Text {
                    width: parent.width
                    text: model.subtitle
                    font.pixelSize: 11
                    color: Theme.text2
                    elide: Text.ElideRight
                }
            }
            EqBars {
                id: eq
                anchors.right: parent.right
                anchors.rightMargin: 8
                anchors.verticalCenter: parent.verticalCenter
                visible: parent.cur && Player.isPlaying
                width: visible ? implicitWidth : 0
                running: visible && Player.state === "playing"
                height: 12
            }
            MouseArea {
                id: a
                anchors.fill: parent
                hoverEnabled: true
                cursorShape: Qt.PointingHandCursor
                acceptedButtons: Qt.LeftButton | Qt.RightButton
                onClicked: (m) => {
                    if (m.button === Qt.RightButton) App.stationMenu(Library.favoritesModel.get(index))
                    else if (parent.cur) Player.toggle()
                    else Player.playStation(Library.favoritesModel.get(index))
                }
            }
        }
    }

    Item {
        id: bottomBox
        anchors { left: parent.left; right: parent.right; bottom: parent.bottom; margins: 14 }
        height: 40
        NavItem {
            width: parent.width
            icon: "settings"
            text: qsTr("Настройки")
            current: side.page === "settings"
            onClicked: side.navigate("settings")
        }
    }
}
