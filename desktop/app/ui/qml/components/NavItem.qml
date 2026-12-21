import QtQuick

Rectangle {
    id: root
    property string icon: ""
    property string text: ""
    property bool current: false
    property string badge: ""          // счётчик справа
    property color badgeColor: "transparent"   // не прозрачный — цветной значок (идёт запись)
    signal clicked()
    height: 38
    radius: 8
    color: current || area.containsMouse ? (Theme.isDark ? Theme.cardHover : Theme.hl) : "transparent"
    Icon {
        id: ic
        x: 10
        anchors.verticalCenter: parent.verticalCenter
        name: root.icon
        size: 18
        color: root.current || area.containsMouse ? Theme.text : Theme.text2
    }
    Text {
        anchors { left: ic.right; leftMargin: 12; right: b.left; rightMargin: 6; verticalCenter: parent.verticalCenter }
        text: root.text
        font.pixelSize: 14
        font.weight: root.current ? Font.DemiBold : Font.Normal
        color: root.current || area.containsMouse ? Theme.text : Theme.text2
        elide: Text.ElideRight
    }
    Rectangle {
        id: b
        visible: root.badge !== ""
        anchors { right: parent.right; rightMargin: 8; verticalCenter: parent.verticalCenter }
        width: visible ? bt.implicitWidth + 10 : 0
        height: 17
        radius: 8
        color: root.badgeColor.a > 0 ? root.badgeColor : Theme.hl
        Text { id: bt; anchors.centerIn: parent; text: root.badge; font.pixelSize: 10
               color: root.badgeColor.a > 0 ? "white" : Theme.text2; font.weight: root.badgeColor.a > 0 ? Font.DemiBold : Font.Normal }
    }
    MouseArea {
        id: area
        anchors.fill: parent
        hoverEnabled: true
        cursorShape: Qt.PointingHandCursor
        onClicked: root.clicked()
    }
}
