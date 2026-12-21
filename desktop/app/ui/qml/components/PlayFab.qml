import QtQuick

// Круглая кнопка ▶ поверх обложки (появляется при наведении)
Rectangle {
    id: root
    property bool shown: false
    signal clicked()
    width: 42; height: 42; radius: 21
    color: Theme.btn
    opacity: shown ? 1 : 0
    visible: opacity > 0
    property real lift: shown ? 0 : 6
    Behavior on lift { NumberAnimation { duration: 160 } }
    Behavior on opacity { NumberAnimation { duration: 160 } }
    transform: Translate { y: root.lift }
    Icon { anchors.centerIn: parent; anchors.horizontalCenterOffset: 1; name: "play"; size: 16; color: Theme.btnIcon }
    MouseArea { anchors.fill: parent; cursorShape: Qt.PointingHandCursor; onClicked: root.clicked() }
}
