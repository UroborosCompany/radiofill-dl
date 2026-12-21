import QtQuick
import QtQuick.Controls

// Маленькая кнопка с текстом (.off button в макете): «−0,5», «A+»
Rectangle {
    id: root
    property string text: ""
    property string tip: ""
    signal clicked()
    implicitWidth: lbl.implicitWidth + 16
    implicitHeight: 26
    anchors.verticalCenter: parent ? parent.verticalCenter : undefined
    radius: 7
    color: area.pressed ? Theme.hl : (area.containsMouse ? Theme.cardHover : Theme.card)
    border.color: Theme.line
    opacity: enabled ? 1 : 0.5
    Text {
        id: lbl
        anchors.centerIn: parent
        text: root.text
        color: Theme.text
        font.pixelSize: 12
        font.weight: Font.DemiBold
    }
    MouseArea {
        id: area
        anchors.fill: parent
        hoverEnabled: true
        cursorShape: Qt.PointingHandCursor
        onClicked: root.clicked()
    }
    AppToolTip { visible: root.tip !== "" && area.containsMouse; text: root.tip; delay: 500 }
}
