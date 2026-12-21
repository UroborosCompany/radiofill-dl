import QtQuick
import QtQuick.Controls

// Звонит будильник: «Отложить на 10 мин» / «Слушать дальше» / «Выключить» (этап 5.3)
Popup {
    id: ring
    objectName: "alarmRing"
    parent: Overlay.overlay
    anchors.centerIn: parent
    width: 420
    modal: true
    focus: true
    padding: 28
    closePolicy: Popup.NoAutoClose
    visible: Timers.ringing
    Overlay.modal: Rectangle { color: "#99000000" }
    background: Rectangle {
        color: Theme.popup
        radius: 18
        border.color: Theme.line
    }
    readonly property var info: Timers.ringInfo

    property string clock: Qt.formatTime(new Date(), "HH:mm")
    Timer { running: ring.visible; interval: 1000; repeat: true; triggeredOnStart: true
            onTriggered: ring.clock = Qt.formatTime(new Date(), "HH:mm") }

    contentItem: Column {
        spacing: 16
        Item {
            width: parent.width
            height: 64
            Icon {
                id: bell
                anchors.centerIn: parent
                name: "alarm"
                size: 46
                color: Theme.text
                SequentialAnimation on rotation {
                    running: ring.visible
                    loops: Animation.Infinite
                    NumberAnimation { to: 12; duration: 90 }
                    NumberAnimation { to: -12; duration: 180 }
                    NumberAnimation { to: 8; duration: 140 }
                    NumberAnimation { to: 0; duration: 90 }
                    PauseAnimation { duration: 1400 }
                }
            }
        }
        Text {
            width: parent.width
            horizontalAlignment: Text.AlignHCenter
            text: ring.clock
            color: Theme.text
            font.pixelSize: 54
            font.weight: Font.Bold
            font.features: { "tnum": 1 }
        }
        Column {
            width: parent.width
            spacing: 4
            Text {
                width: parent.width
                horizontalAlignment: Text.AlignHCenter
                text: ring.info.label || qsTr("Будильник")
                color: Theme.text
                font.pixelSize: 17
                font.weight: Font.DemiBold
                elide: Text.ElideRight
            }
            Text {
                width: parent.width
                horizontalAlignment: Text.AlignHCenter
                text: {
                    var s = ring.info.sourceName || ""
                    if (Player.hasSong) s += (s ? " — " : "") + (Player.songArtist ? Player.songArtist + " · " : "") + Player.songTitle
                    else if (Player.isBusy) s += (s ? " · " : "") + qsTr("подключение…")
                    return s
                }
                color: Theme.text2
                font.pixelSize: 13
                elide: Text.ElideRight
            }
        }
        Item { width: 1; height: 4 }
        Rectangle {
            width: parent.width
            height: 52
            radius: 26
            color: Theme.btn
            scale: snA.pressed ? 0.98 : 1
            Text {
                anchors.centerIn: parent
                text: qsTr("Отложить на ") + Timers.snoozeMinutes + qsTr(" мин")
                color: Theme.btnIcon
                font.pixelSize: 15
                font.weight: Font.Bold
            }
            MouseArea { id: snA; anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: Timers.snooze() }
        }
        Row {
            anchors.horizontalCenter: parent.horizontalCenter
            spacing: 10
            PillButton { text: qsTr("Слушать дальше"); onClicked: Timers.keepPlaying() }
            PillButton { icon: "stop"; text: qsTr("Выключить"); onClicked: Timers.dismiss() }
        }
    }
}
