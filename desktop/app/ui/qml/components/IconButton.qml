import QtQuick
import QtQuick.Controls

// Круглая/скруглённая кнопка-иконка в стиле макета (.ic)
Item {
    id: root
    property string icon: ""
    property real iconSize: 18
    property bool active: false        // подсветка + точка снизу
    property bool showDot: true
    property bool danger: false
    property string tip: ""
    property bool tipBelow: false      // подсказка под кнопкой (у верхнего края всплывающих окон)
    property color iconColor: !enabled ? Theme.dim
                              : danger ? Theme.red
                              : (active || area.containsMouse) ? Theme.text : Theme.text2
    property alias hovered: area.containsMouse
    property bool acceptRight: false   // правый клик → rightClicked (меню)
    signal clicked(var mouse)
    signal rightClicked()
    signal wheel(var wheel)

    implicitWidth: iconSize + 14
    implicitHeight: iconSize + 14
    opacity: enabled ? 1 : 0.55

    Rectangle {
        anchors.fill: parent
        radius: 8
        color: root.active && root.showDot ? Theme.hl : (area.pressed ? Theme.hl : "transparent")
    }
    Icon {
        anchors.centerIn: parent
        name: root.icon
        size: root.iconSize
        color: root.iconColor
        scale: area.pressed ? 0.92 : 1
        Behavior on scale { NumberAnimation { duration: 80 } }
    }
    Rectangle {
        visible: root.active && root.showDot
        width: 4; height: 4; radius: 2
        color: Theme.text
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.bottom: parent.bottom
        anchors.bottomMargin: 1
    }
    MouseArea {
        id: area
        anchors.fill: parent
        hoverEnabled: true
        cursorShape: root.enabled ? Qt.PointingHandCursor : Qt.ArrowCursor
        acceptedButtons: root.acceptRight ? (Qt.LeftButton | Qt.RightButton) : Qt.LeftButton
        onClicked: (m) => { if (m.button === Qt.RightButton) root.rightClicked(); else root.clicked(m) }
        onWheel: (w) => root.wheel(w)
    }
    AppToolTip { visible: root.tip !== "" && area.containsMouse; text: root.tip; below: root.tipBelow }
}
