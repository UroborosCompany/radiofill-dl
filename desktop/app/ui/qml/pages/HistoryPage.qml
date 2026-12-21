import QtQuick
import QtQuick.Controls
import "../components"

Item {
    id: page
    property string tab: "songs"

    Column {
        id: head
        x: 26
        width: page.width - 52
        spacing: 14
        Item {
            width: parent.width
            height: title.height
            PageTitle { id: title; text: qsTr("История") }
            PillButton {
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                icon: "trash"
                text: qsTr("Очистить")
                enabled: Library.songsModel.count > 0 || Library.recentModel.count > 0
                onClicked: confirm.open()
            }
        }
        Item {
            width: parent.width
            height: 38
            Segmented {
                id: seg
                anchors.verticalCenter: parent.verticalCenter
                options: [{ value: "songs", label: qsTr("Песни из эфира") }, { value: "stations", label: qsTr("Станции") }]
                value: page.tab
                onPicked: (v) => page.tab = v
            }
            Rectangle {
                visible: page.tab === "songs"
                anchors { right: parent.right; verticalCenter: parent.verticalCenter }
                width: Math.min(320, parent.width - seg.width - 20)
                height: 36; radius: 18
                color: Theme.input
                border.color: songFilter.activeFocus ? Theme.text2 : Theme.line
                Icon { id: fi; x: 12; anchors.verticalCenter: parent.verticalCenter; name: "search"; size: 15; color: Theme.text2 }
                TextField {
                    id: songFilter
                    objectName: "historyFilter"
                    anchors { left: fi.right; leftMargin: 6; right: clr.left; top: parent.top; bottom: parent.bottom }
                    placeholderText: qsTr("Поиск по песням и станциям")
                    placeholderTextColor: Theme.text2
                    color: Theme.text
                    font.pixelSize: 13
                    selectByMouse: true
                    background: Item {}
                    onTextChanged: filterTimer.restart()
                    Keys.onEscapePressed: { text = ""; focus = false }
                }
                IconButton {
                    id: clr
                    anchors { right: parent.right; rightMargin: 4; verticalCenter: parent.verticalCenter }
                    visible: songFilter.text !== ""
                    width: visible ? implicitWidth : 0
                    icon: "close"; iconSize: 13
                    onClicked: songFilter.text = ""
                }
                Timer { id: filterTimer; interval: 250; onTriggered: Library.filterSongs(songFilter.text) }
            }
        }
    }

    // ---------- песни ----------
    ListView {
        id: songs
        visible: page.tab === "songs"
        anchors { left: parent.left; right: parent.right; top: head.bottom; bottom: parent.bottom; topMargin: 12 }
        leftMargin: 26
        rightMargin: 26
        bottomMargin: 20
        clip: true
        model: Library.songsModel
        boundsBehavior: Flickable.StopAtBounds
        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }
        section.property: "day"
        section.delegate: Text {
            required property string section
            text: section
            color: Theme.text
            font.pixelSize: 15
            font.weight: Font.Bold
            topPadding: 14
            bottomPadding: 6
        }
        delegate: Rectangle {
            id: row
            required property var model
            function info() { return { artist: model.artist, title: model.title, text: model.text,
                                       station: model.station, stationUuid: model.stationUuid } }
            width: songs.width - 52
            height: 52
            radius: 8
            color: a.containsMouse ? Theme.hl : "transparent"
            Text {
                id: tm
                x: 10
                anchors.verticalCenter: parent.verticalCenter
                text: model.time
                color: Theme.text2
                font.pixelSize: 12
                font.features: { "tnum": 1 }
            }
            Icon {
                id: ni
                anchors { left: tm.right; leftMargin: 14; verticalCenter: parent.verticalCenter }
                name: "note"; size: 16; color: Theme.text2
            }
            Column {
                anchors { left: ni.right; leftMargin: 12; right: st.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
                Text { width: parent.width; text: model.title; color: Theme.text; font.pixelSize: 14; elide: Text.ElideRight }
                Text { width: parent.width; text: model.artist; visible: text !== ""; color: Theme.text2; font.pixelSize: 12; elide: Text.ElideRight }
            }
            Text {
                id: st
                anchors { right: cp.left; rightMargin: 8; verticalCenter: parent.verticalCenter }
                width: Math.min(implicitWidth, parent.width * 0.3)
                text: model.station
                color: Theme.text2
                font.pixelSize: 12
                elide: Text.ElideRight
            }
            readonly property bool starred: Heard.rev >= 0 && Heard.isStarred(model.artist, model.title)
            readonly property bool hot: a.containsMouse || yb.hovered || sb.hovered || yb2.hovered
            Row {
                id: cp
                anchors { right: parent.right; rightMargin: 6; verticalCenter: parent.verticalCenter }
                spacing: 0
                IconButton {
                    id: yb
                    icon: "yt"; iconSize: 15
                    opacity: row.hot ? 1 : 0
                    tip: qsTr("Включить на YouTube")
                    onClicked: Heard.play(model.artist, model.title)
                }
                IconButton {
                    id: sb
                    icon: row.starred ? "starFill" : "star"; iconSize: 15
                    iconColor: row.starred ? Theme.text : (hovered ? Theme.text : Theme.text2)
                    opacity: row.hot || row.starred ? 1 : 0
                    tip: row.starred ? qsTr("Убрать из «Услышано на радио»") : qsTr("В «Услышано на радио»")
                    onClicked: Heard.toggle(model.artist, model.title, model.station, model.stationUuid)
                }
                IconButton {
                    id: yb2
                    icon: "more"; iconSize: 15
                    opacity: row.hot ? 1 : 0
                    tip: qsTr("Ещё")
                    onClicked: App.songMenu(row.info())
                }
            }
            MouseArea {
                id: a
                anchors.fill: parent
                z: -1
                hoverEnabled: true
                acceptedButtons: Qt.LeftButton | Qt.RightButton
                onClicked: (m) => { if (m.button === Qt.RightButton) App.songMenu(row.info()) }
                onDoubleClicked: Heard.play(model.artist, model.title)
            }
        }
    }
    EmptyState {
        anchors.centerIn: parent
        visible: page.tab === "songs" && Library.songsModel.count === 0
        icon: "note"
        title: songFilter.text !== "" ? qsTr("Ничего не нашлось") : qsTr("Песен пока нет")
        text: songFilter.text !== "" ? qsTr("Попробуйте другое слово — ищется по исполнителю, названию и станции.")
              : qsTr("Здесь появятся песни, которые звучали в эфире ваших станций (если станция передаёт их названия).")
    }

    // ---------- станции ----------
    StationGrid {
        visible: page.tab === "stations"
        anchors { left: parent.left; right: parent.right; top: head.bottom; bottom: parent.bottom; topMargin: 12 }
        stationModel: Library.recentModel
    }
    EmptyState {
        anchors.centerIn: parent
        visible: page.tab === "stations" && Library.recentModel.count === 0
        icon: "clock"
        title: qsTr("Вы ещё ничего не слушали")
    }

    Dialog {
        id: confirm
        anchors.centerIn: parent
        modal: true
        title: qsTr("Очистить историю?")
        standardButtons: Dialog.Ok | Dialog.Cancel
        onAccepted: Library.clearHistory()
        background: Rectangle { color: Theme.popup; radius: 12; border.color: Theme.line }
        header: Text { text: confirm.title; color: Theme.text; font.pixelSize: 16; font.weight: Font.Bold; padding: 18; bottomPadding: 4 }
        contentItem: Text {
            text: qsTr("Будут удалены история станций и список песен из эфира.\n«Мои станции» останутся.")
            color: Theme.text2
            font.pixelSize: 13
            wrapMode: Text.WordWrap
        }
        Component.onCompleted: {
            standardButton(Dialog.Ok).text = qsTr("Очистить")
            standardButton(Dialog.Cancel).text = qsTr("Отмена")
        }
    }
}
