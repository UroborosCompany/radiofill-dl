import QtQuick

// Анимированные «пляшущие» полоски — признак станции, которая сейчас играет
Row {
    id: root
    property bool running: true
    property color color: Theme.text
    spacing: 2
    height: 14
    Repeater {
        model: 3
        Rectangle {
            width: 3
            radius: 1.5
            color: root.color
            anchors.bottom: parent.bottom
            height: root.height * 0.4
            SequentialAnimation on height {
                running: root.running
                loops: Animation.Infinite
                NumberAnimation { to: root.height * (0.9 - index * 0.15); duration: 260 + index * 90; easing.type: Easing.InOutQuad }
                NumberAnimation { to: root.height * (0.25 + index * 0.1); duration: 300 + index * 70; easing.type: Easing.InOutQuad }
            }
        }
    }
}
