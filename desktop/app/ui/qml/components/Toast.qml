import QtQuick

// Всплывающие уведомления внизу по центру
Item {
    id: root
    property var queue: []
    width: box.width
    height: box.height

    function show(text) {
        if (box.opacity > 0 && label.text === text) { timer.restart(); return }
        if (box.opacity > 0) { queue.push(text); return }
        label.text = text
        box.opacity = 1
        timer.restart()
    }

    Rectangle {
        id: box
        width: Math.min(label.implicitWidth + 36, 560)
        height: label.implicitHeight + 20
        radius: 10
        color: Theme.popup
        border.color: Theme.line
        opacity: 0
        visible: opacity > 0
        Behavior on opacity { NumberAnimation { duration: 180 } }
        Text {
            id: label
            anchors.centerIn: parent
            width: Math.min(implicitWidth, 524)
            color: Theme.text
            font.pixelSize: 13
            wrapMode: Text.WordWrap
            horizontalAlignment: Text.AlignHCenter
        }
    }
    Timer {
        id: timer
        interval: 2600
        onTriggered: {
            box.opacity = 0
            if (root.queue.length) next.start()
        }
    }
    Timer {
        id: next
        interval: 260
        onTriggered: root.show(root.queue.shift())
    }
}
