import QtQuick
import QtQuick.Controls
import "../components"

// «Услышано на радио» — песни, отмеченные ⭐ во время эфира (ТЗ §7.5, §8)
Item {
    id: page

    Column {
        id: head
        x: 26
        width: page.width - 52
        spacing: 6
        Item {
            width: parent.width
            height: title.height
            PageTitle { id: title; text: qsTr("Услышано на радио") }
            Row {
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                spacing: 8
                PillButton {
                    primary: true
                    icon: "play"
                    text: qsTr("Слушать всё")
                    enabled: Heard.count > 0 && !Heard.busy
                    onClicked: Heard.playAll()
                }
                PillButton {
                    icon: "playlistAdd"
                    text: qsTr("Создать плейлист")
                    enabled: Heard.count > 0 && !Heard.busy
                    onClicked: Heard.createPlaylist()
                }
                PillButton {
                    icon: "search"
                    text: qsTr("Найти все")
                    visible: Heard.count > Heard.foundCount
                    enabled: !Heard.busy
                    onClicked: Heard.findAll()
                }
                IconButton {
                    icon: "trash"
                    enabled: Heard.count > 0
                    tip: qsTr("Очистить список")
                    onClicked: confirm.open()
                }
            }
        }
        Row {
            spacing: 8
            height: 22
            Spinner { visible: Heard.busy; size: 16; anchors.verticalCenter: parent.verticalCenter }
            Text {
                anchors.verticalCenter: parent.verticalCenter
                text: Heard.busy ? Heard.busyText
                      : Heard.count === 0 ? ""
                      : Heard.count + " " + page.plural(Heard.count, qsTr("песня"), qsTr("песни"), qsTr("песен"))
                        + qsTr(" · найдено на YouTube Music: ") + Heard.foundCount
                color: Theme.text2
                font.pixelSize: 13
            }
        }
    }

    function plural(n, one, few, many) {
        if (Settings.activeLanguage === "en") return n === 1 ? one : many
        var m10 = n % 10, m100 = n % 100
        if (m10 === 1 && m100 !== 11) return one
        if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return few
        return many
    }

    ListView {
        id: list
        anchors { left: parent.left; right: parent.right; top: head.bottom; bottom: parent.bottom; topMargin: 8 }
        leftMargin: 26
        rightMargin: 26
        bottomMargin: 20
        clip: true
        model: Heard.model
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
            readonly property bool hot: a.containsMouse || pb.hovered || rb.hovered || mb.hovered
            function info() { return { artist: model.artist, title: model.title, text: model.text,
                                       station: model.station, stationUuid: model.stationUuid } }
            width: list.width - 52
            height: 60
            radius: 8
            color: hot ? Theme.hl : "transparent"

            Item {
                id: art
                x: 8
                width: 44; height: 44
                anchors.verticalCenter: parent.verticalCenter
                Cover {
                    anchors.fill: parent
                    source: model.thumb
                    fallbackIcon: "star"
                    radius: 6
                }
                Rectangle {
                    anchors.fill: parent
                    radius: 6
                    color: "#80000000"
                    visible: row.hot
                    Icon { anchors.centerIn: parent; name: "play"; size: 18; color: "white" }
                }
            }
            Column {
                anchors { left: art.right; leftMargin: 12; right: meta.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
                spacing: 2
                Text { width: parent.width; text: model.title; color: Theme.text; font.pixelSize: 14; elide: Text.ElideRight }
                Text { width: parent.width; text: model.artist; visible: text !== ""; color: Theme.text2; font.pixelSize: 12; elide: Text.ElideRight }
            }
            Column {
                id: meta
                anchors { right: btns.left; rightMargin: 10; verticalCenter: parent.verticalCenter }
                width: Math.min(260, row.width * 0.32)
                spacing: 2
                Text {
                    width: parent.width
                    horizontalAlignment: Text.AlignRight
                    text: model.station + (model.station ? " · " : "") + model.time
                    color: Theme.text2
                    font.pixelSize: 12
                    elide: Text.ElideLeft
                }
                Row {
                    anchors.right: parent.right
                    spacing: 5
                    Spinner { visible: model.state === "searching"; size: 12; anchors.verticalCenter: parent.verticalCenter }
                    Text {
                        text: model.state === "searching" ? qsTr("ищем на YouTube Music…")
                              : model.state === "found" ? "✓ YouTube Music"
                              : model.state === "none" ? qsTr("не найдено — откроется поиск")
                              : ""
                        color: model.state === "found" ? Theme.text : Theme.text2
                        opacity: model.state === "found" ? 0.75 : 1
                        font.pixelSize: 11
                    }
                }
            }
            Row {
                id: btns
                anchors { right: parent.right; rightMargin: 6; verticalCenter: parent.verticalCenter }
                IconButton {
                    id: pb
                    icon: "yt"; iconSize: 15
                    opacity: row.hot ? 1 : 0
                    tip: qsTr("Включить на YouTube")
                    onClicked: Heard.play(model.artist, model.title)
                }
                IconButton {
                    id: rb
                    icon: "starFill"; iconSize: 15
                    iconColor: hovered ? Theme.text2 : Theme.text
                    tip: qsTr("Убрать из «Услышано на радио»")
                    onClicked: Heard.remove(model.key)
                }
                IconButton {
                    id: mb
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
                onClicked: (m) => {
                    if (m.button === Qt.RightButton) App.songMenu(row.info())
                    else if (m.x < art.x + art.width + 4) Heard.play(model.artist, model.title)
                }
                onDoubleClicked: Heard.play(model.artist, model.title)
            }
        }
    }

    EmptyState {
        anchors.centerIn: parent
        visible: Heard.count === 0
        icon: "star"
        title: qsTr("Отмечайте песни из эфира")
        text: qsTr("Понравилась песня на радио? Нажмите звёздочку рядом с названием (или Ctrl+B) — она сохранится здесь вместе со станцией и временем. ")
              + qsTr("Отсюда её можно включить на YouTube Music, слушать всё подряд или собрать плейлист.")
    }

    Dialog {
        id: confirm
        anchors.centerIn: parent
        modal: true
        title: qsTr("Очистить «Услышано на радио»?")
        standardButtons: Dialog.Ok | Dialog.Cancel
        onAccepted: Heard.clearAll()
        background: Rectangle { color: Theme.popup; radius: 12; border.color: Theme.line }
        header: Text { text: confirm.title; color: Theme.text; font.pixelSize: 16; font.weight: Font.Bold; padding: 18; bottomPadding: 4 }
        contentItem: Text {
            text: qsTr("Все отмеченные песни будут удалены из списка.\nИстория эфира и плейлисты останутся.")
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
