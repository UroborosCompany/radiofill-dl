import QtQuick

// Горизонтальный ползунок для настроек: перетаскивание, колесо ±step, двойной клик — значение по умолчанию.
// centered: заливка идёт от середины (для баланса).
Item {
    id: root
    property real value: 0
    property real from: 0
    property real to: 1
    property real step: 0.05
    property real defaultValue: 0
    property bool centered: false
    property string valueText: ""
    signal moved(real v)

    implicitWidth: 260
    implicitHeight: 28

    function snap(v) { return Math.max(from, Math.min(to, Math.round(v / step) * step)) }
    readonly property real frac: (Math.max(from, Math.min(to, value)) - from) / (to - from)
    property real _acc: 0

    Item {
        id: tr
        anchors { left: parent.left; right: label.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
        height: parent.height
        readonly property real hx: root.frac * width
        readonly property real cx: root.centered ? width / 2 : 0
        Rectangle {
            id: track
            anchors.verticalCenter: parent.verticalCenter
            width: parent.width
            height: area.containsMouse || area.pressed ? 6 : 4
            radius: height / 2
            color: Theme.track
            Behavior on height { NumberAnimation { duration: 100 } }
        }
        Rectangle {
            visible: root.centered
            x: tr.cx - 0.5; width: 1; height: 12
            anchors.verticalCenter: parent.verticalCenter
            color: Theme.text2; opacity: 0.6
        }
        Rectangle {
            anchors.verticalCenter: parent.verticalCenter
            x: Math.min(tr.hx, tr.cx)
            width: Math.abs(tr.hx - tr.cx)
            height: track.height
            radius: height / 2
            gradient: Gradient {
                orientation: Gradient.Horizontal
                GradientStop { position: 0; color: Theme.fill1 }
                GradientStop { position: 1; color: Theme.fill2 }
            }
        }
        Rectangle {
            x: tr.hx - width / 2
            anchors.verticalCenter: parent.verticalCenter
            width: area.pressed ? 16 : 14; height: width; radius: width / 2
            color: Theme.fill2
            border.color: Theme.isDark ? "#55000000" : "#33000000"
        }
        MouseArea {
            id: area
            anchors.fill: parent
            hoverEnabled: true
            cursorShape: Qt.PointingHandCursor
            function valueAt(x) { return root.snap(root.from + Math.max(0, Math.min(1, x / tr.width)) * (root.to - root.from)) }
            onPressed: (m) => root.moved(valueAt(m.x))
            onPositionChanged: (m) => { if (pressed) root.moved(valueAt(m.x)) }
            onDoubleClicked: root.moved(root.defaultValue)
            onWheel: (w) => {
                var d = w.angleDelta.y !== 0 ? w.angleDelta.y : -w.angleDelta.x
                if (w.inverted) d = -d
                root._acc += d
                var s = root._acc > 0 ? Math.floor(root._acc / 120) : Math.ceil(root._acc / 120)
                if (s === 0 && Math.abs(d) >= 120) s = d > 0 ? 1 : -1
                if (s !== 0) { root._acc -= s * 120; root.moved(root.snap(root.value + s * root.step)) }
                w.accepted = true
            }
        }
    }
    Text {
        id: label
        anchors { right: parent.right; verticalCenter: parent.verticalCenter }
        width: 64
        horizontalAlignment: Text.AlignRight
        text: root.valueText
        color: Theme.text
        font.pixelSize: 12
        font.features: { "tnum": 1 }
    }
}
