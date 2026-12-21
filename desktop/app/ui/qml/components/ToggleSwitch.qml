import QtQuick

Item {
    id: root
    property bool checked: false
    signal toggled(bool value)
    implicitWidth: 40
    implicitHeight: 22
    Rectangle {
        anchors.fill: parent
        radius: height / 2
        color: root.checked ? Theme.fill2 : Theme.track
        Behavior on color { ColorAnimation { duration: 140 } }
        Rectangle {
            width: parent.height - 6; height: width; radius: width / 2
            y: 3
            x: root.checked ? parent.width - width - 3 : 3
            color: root.checked ? Theme.btnIcon : "#FFFFFF"
            Behavior on x { NumberAnimation { duration: 140; easing.type: Easing.OutCubic } }
        }
    }
    MouseArea {
        anchors.fill: parent
        cursorShape: Qt.PointingHandCursor
        onClicked: root.toggled(!root.checked)
    }
}
