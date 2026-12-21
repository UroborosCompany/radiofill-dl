import QtQuick

// Вертикальный ползунок полосы эквалайзера: перетаскивание, колесо ±step, двойной клик — сброс в 0
Item {
    id: root
    objectName: "eqBand_" + label
    property real value: 0
    property real from: -12
    property real to: 12
    property real step: 0.5
    property string label: ""
    property string valueText: fmt(value)
    property bool accent: false        // Preamp выделяем цветом подписи
    signal moved(real v)
    signal nudged(real delta)
    signal reset()

    implicitWidth: 44
    implicitHeight: 170

    function fmt(v) {
        var r = Math.round(v * 2) / 2
        if (r === 0) return "0"
        var s = Math.abs(r) % 1 === 0 ? Math.abs(r).toFixed(0) : Math.abs(r).toFixed(1).replace(".", ",")
        return (r > 0 ? "+" : "−") + s
    }
    function clampSnap(v) {
        v = Math.round(v / step) * step
        return Math.max(from, Math.min(to, v))
    }
    readonly property real frac: (Math.max(from, Math.min(to, value)) - from) / (to - from)
    readonly property real zeroFrac: (0 - from) / (to - from)
    property real _acc: 0

    Text {
        id: valueLbl
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.top: parent.top
        text: root.valueText
        color: area.pressed || area.containsMouse ? Theme.text : (root.value !== 0 ? Theme.text : Theme.text2)
        font.pixelSize: 11
        font.weight: Font.DemiBold
        font.features: { "tnum": 1 }
    }

    Item {
        id: trackArea
        anchors { top: valueLbl.bottom; bottom: nameLbl.top; topMargin: 8; bottomMargin: 8 }
        anchors.horizontalCenter: parent.horizontalCenter
        width: parent.width
        readonly property real h: height
        readonly property real handleY: (1 - root.frac) * h
        readonly property real zeroY: (1 - root.zeroFrac) * h

        Rectangle {
            id: track
            anchors.horizontalCenter: parent.horizontalCenter
            width: area.containsMouse || area.pressed ? 6 : 4
            height: parent.height
            radius: width / 2
            color: Theme.track
            Behavior on width { NumberAnimation { duration: 100 } }
        }
        // отметка нуля
        Rectangle {
            anchors.horizontalCenter: parent.horizontalCenter
            y: trackArea.zeroY - 0.5
            width: 14; height: 1
            color: Theme.text2
            opacity: 0.5
        }
        // заливка от нуля до ручки
        Rectangle {
            anchors.horizontalCenter: parent.horizontalCenter
            width: track.width
            radius: width / 2
            y: Math.min(trackArea.handleY, trackArea.zeroY)
            height: Math.abs(trackArea.handleY - trackArea.zeroY)
            gradient: Gradient {
                GradientStop { position: 0; color: Theme.fill2 }
                GradientStop { position: 1; color: Theme.fill1 }
            }
        }
        Rectangle {
            id: handle
            anchors.horizontalCenter: parent.horizontalCenter
            y: trackArea.handleY - height / 2
            width: area.pressed ? 18 : 16
            height: width
            radius: width / 2
            color: Theme.fill2
            border.color: Theme.isDark ? "#55000000" : "#33000000"
            border.width: 1
            Behavior on width { NumberAnimation { duration: 80 } }
        }

        MouseArea {
            id: area
            anchors.fill: parent
            anchors.margins: -6
            hoverEnabled: true
            cursorShape: Qt.PointingHandCursor
            property real grabOffset: 0
            function valueAt(y) {
                var yy = y - 6 - grabOffset          // учитываем отрицательные поля области
                var f = 1 - Math.max(0, Math.min(trackArea.h, yy)) / trackArea.h
                return root.clampSnap(root.from + f * (root.to - root.from))
            }
            onPressed: (m) => {
                var hy = trackArea.handleY + 6
                grabOffset = Math.abs(m.y - hy) <= 11 ? m.y - hy : 0
                var v = valueAt(m.y)
                if (v !== root.value) root.moved(v)
            }
            onPositionChanged: (m) => {
                if (!pressed) return
                var v = valueAt(m.y)
                if (v !== root.value) root.moved(v)
            }
            onDoubleClicked: root.reset()
            onWheel: (w) => {
                var d = w.angleDelta.y !== 0 ? w.angleDelta.y : -w.angleDelta.x
                if (w.inverted) d = -d
                root._acc += d
                var steps = root._acc > 0 ? Math.floor(root._acc / 120) : Math.ceil(root._acc / 120)
                if (steps === 0 && Math.abs(d) >= 120) steps = d > 0 ? 1 : -1
                if (steps !== 0) {
                    root._acc -= steps * 120
                    root.nudged(steps * root.step)
                }
                w.accepted = true
            }
        }
    }

    Text {
        id: nameLbl
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.bottom: parent.bottom
        text: root.label
        color: root.accent ? Theme.text : Theme.text2
        font.pixelSize: 11
        font.weight: root.accent ? Font.DemiBold : Font.Normal
    }
}
