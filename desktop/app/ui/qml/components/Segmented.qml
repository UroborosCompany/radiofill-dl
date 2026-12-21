import QtQuick

// Переключатель-сегменты (.seg в макете)
Rectangle {
    id: root
    property var options: []      // [{value, label}]
    property string value: ""
    signal picked(string value)
    implicitHeight: 34
    implicitWidth: row.implicitWidth + 6
    radius: 10
    color: Theme.card
    border.color: Theme.line
    Row {
        id: row
        anchors.centerIn: parent
        spacing: 2
        Repeater {
            model: root.options
            Rectangle {
                required property var modelData
                readonly property bool on: modelData.value === root.value
                height: 28
                width: t.implicitWidth + 22
                radius: 7
                color: on ? Theme.cardHover : (a.containsMouse ? Theme.hl : "transparent")
                Text {
                    id: t
                    anchors.centerIn: parent
                    text: modelData.label
                    font.pixelSize: 12
                    font.weight: parent.on ? Font.DemiBold : Font.Normal
                    color: parent.on ? Theme.text : Theme.text2
                }
                MouseArea {
                    id: a
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: root.picked(modelData.value)
                }
            }
        }
    }
}
