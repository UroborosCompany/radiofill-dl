import QtQuick

// Кнопка-«таблетка» (.pill) — для фильтров и действий
Rectangle {
    id: root
    property string text: ""
    property string icon: ""
    property bool checked: false
    property bool primary: false
    property real maxWidth: 0          // > 0 — не шире этого, длинный текст обрезается «…»
    readonly property real iconSpace: icon !== "" ? 23 : 0
    signal clicked()
    implicitHeight: 34
    implicitWidth: lbl.implicitWidth + iconSpace + 28    // от implicitWidth текста — без петли привязок
    width: maxWidth > 0 ? Math.min(implicitWidth, maxWidth) : implicitWidth
    radius: height / 2
    color: primary ? Theme.btn : checked ? Theme.text : (area.containsMouse ? Theme.cardHover : Theme.card)
    border.color: checked || primary ? "transparent" : Theme.line
    opacity: enabled ? 1 : 0.5
    Behavior on color { ColorAnimation { duration: 120 } }
    Row {
        id: row
        anchors.centerIn: parent
        spacing: 8
        Icon {
            visible: root.icon !== ""
            anchors.verticalCenter: parent.verticalCenter
            name: root.icon
            size: 15
            color: lbl.color
        }
        Text {
            id: lbl
            anchors.verticalCenter: parent.verticalCenter
            text: root.text
            width: Math.min(implicitWidth, root.width - root.iconSpace - 28)
            elide: Text.ElideRight
            font.pixelSize: 13
            font.weight: Font.DemiBold
            color: root.primary ? Theme.btnIcon : root.checked ? Theme.bg2 : Theme.text
        }
    }
    MouseArea {
        id: area
        anchors.fill: parent
        hoverEnabled: true
        cursorShape: Qt.PointingHandCursor
        onClicked: root.clicked()
    }
}
