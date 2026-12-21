import QtQuick

// Полоса перемотки (ТЗ §6.1): клик, перетаскивание с подсказкой, подсказка при наведении,
// колесо ±5 с (Shift ±30 с), прошедшее время слева и длительность справа,
// утолщение при наведении, загруженная часть — светлее.
Item {
    id: root
    property real position: Player.position
    property real duration: Player.duration
    property real buffered: Player.buffered
    property bool canSeek: Player.canSeek
    implicitHeight: 18

    function fmt(s) {
        s = Math.max(0, Math.floor(s || 0))
        var h = Math.floor(s / 3600), m = Math.floor((s % 3600) / 60), sec = s % 60
        var ss = (sec < 10 ? "0" : "") + sec
        return h > 0 ? h + ":" + (m < 10 ? "0" : "") + m + ":" + ss : m + ":" + ss
    }

    property bool dragging: false
    property real dragValue: 0
    readonly property real shown: dragging ? dragValue : position
    readonly property real frac: duration > 0 ? Math.max(0, Math.min(1, shown / duration)) : 0
    readonly property real bufFrac: duration > 0 ? Math.max(0, Math.min(1, buffered / duration)) : 0

    Text {
        id: tCur
        anchors.verticalCenter: parent.verticalCenter
        width: Math.max(implicitWidth, 38)
        horizontalAlignment: Text.AlignRight
        text: root.fmt(root.shown)
        color: Theme.text2
        font.pixelSize: 11
        font.features: { "tnum": 1 }
    }
    Text {
        id: tDur
        anchors.right: parent.right
        anchors.verticalCenter: parent.verticalCenter
        width: Math.max(implicitWidth, 38)
        text: root.duration > 0 ? root.fmt(root.duration) : "–:––"
        color: Theme.text2
        font.pixelSize: 11
        font.features: { "tnum": 1 }
    }

    Item {
        id: bar
        anchors { left: tCur.right; right: tDur.left; leftMargin: 10; rightMargin: 10; verticalCenter: parent.verticalCenter }
        height: 16
        readonly property bool hot: area.containsMouse || root.dragging

        Rectangle {
            id: track
            anchors.verticalCenter: parent.verticalCenter
            width: parent.width
            height: bar.hot && root.canSeek ? 6 : 4
            radius: height / 2
            color: Theme.track
            Behavior on height { NumberAnimation { duration: 120 } }
            // загруженная часть
            Rectangle {
                height: parent.height
                radius: parent.radius
                width: parent.width * root.bufFrac
                color: Theme.isDark ? "#33FFFFFF" : "#26000000"
            }
            // проиграно
            Rectangle {
                height: parent.height
                radius: parent.radius
                width: Math.max(height, parent.width * root.frac)
                visible: root.frac > 0
                gradient: Gradient {
                    orientation: Gradient.Horizontal
                    GradientStop { position: 0; color: Theme.fill1 }
                    GradientStop { position: 1; color: Theme.fill2 }
                }
            }
        }
        // ползунок
        Rectangle {
            width: 12; height: 12; radius: 6
            anchors.verticalCenter: parent.verticalCenter
            x: bar.width * root.frac - width / 2
            color: Theme.fill2
            opacity: bar.hot && root.canSeek ? 1 : 0
            Behavior on opacity { NumberAnimation { duration: 120 } }
        }
        // подсказка времени над курсором
        Rectangle {
            id: tip
            visible: (area.containsMouse || root.dragging) && root.canSeek
            property real tx: root.dragging ? bar.width * root.frac : area.mouseX
            x: Math.max(-width / 2, Math.min(bar.width - width / 2, tx - width / 2))
            y: -height - 8
            width: tipText.implicitWidth + 16
            height: 22
            radius: 6
            color: Theme.card
            border.color: Theme.line
            Text {
                id: tipText
                anchors.centerIn: parent
                text: root.fmt(root.dragging ? root.dragValue
                                            : Math.max(0, Math.min(1, area.mouseX / bar.width)) * root.duration)
                color: Theme.text
                font.pixelSize: 12
            }
        }
        MouseArea {
            id: area
            anchors.fill: parent
            anchors.topMargin: -4
            anchors.bottomMargin: -4
            hoverEnabled: true
            enabled: root.canSeek
            cursorShape: root.canSeek ? Qt.PointingHandCursor : Qt.ArrowCursor
            function valueAt(x) { return Math.max(0, Math.min(1, x / bar.width)) * root.duration }
            onPressed: (m) => { root.dragging = true; root.dragValue = valueAt(m.x) }
            onPositionChanged: (m) => { if (root.dragging) root.dragValue = valueAt(m.x) }
            onReleased: (m) => { Player.seek(valueAt(m.x)); root.dragging = false }
            onCanceled: root.dragging = false
            onWheel: (w) => {
                var step = (w.modifiers & Qt.ShiftModifier) ? 30 : 5
                var d = w.angleDelta.y !== 0 ? w.angleDelta.y : w.angleDelta.x
                if (d !== 0) Player.seekRelative(d > 0 ? step : -step)
            }
        }
    }
}
