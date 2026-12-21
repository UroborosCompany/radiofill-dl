import QtQuick
import QtQuick.Controls

// Пункт меню в стиле приложения (иконка + текст)
MenuItem {
    id: mi
    property string iconName: ""
    implicitHeight: 34
    implicitWidth: 270
    contentItem: Row {
        spacing: 10
        leftPadding: 4
        Icon {
            anchors.verticalCenter: parent.verticalCenter
            name: mi.iconName
            size: 15
            color: mi.enabled ? Theme.text2 : Theme.dim
            visible: mi.iconName !== ""
        }
        Text {
            anchors.verticalCenter: parent.verticalCenter
            text: mi.text
            color: mi.enabled ? Theme.text : Theme.dim
            font.pixelSize: 13
            // длинные названия (плейлисты YouTube Music) — с многоточием, а не обрезкой
            width: Math.min(implicitWidth, mi.availableWidth - 4 - (mi.iconName !== "" ? 25 : 0) - (mi.subMenu ? 22 : 0))
            elide: Text.ElideRight
        }
    }
    arrow: Icon {
        x: mi.width - width - 8
        anchors.verticalCenter: parent.verticalCenter
        visible: !!mi.subMenu
        name: "chevronRight"
        size: 14
        color: Theme.text2
    }
    background: Rectangle {
        radius: 6
        color: mi.highlighted && mi.enabled ? Theme.hl : "transparent"
    }
}
