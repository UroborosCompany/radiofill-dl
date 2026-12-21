import QtQuick
import QtQuick.Controls

// Полка YouTube: заголовок + ряд карточек (альбомы, плейлисты, исполнители, треки)
Column {
    id: shelf
    property string title: ""
    property var items: []
    property int rows: 1
    property real minCell: 168
    property real gap: 16
    property bool expanded: false
    signal openItem(var item)
    signal playItem(var item, int index)

    readonly property int columns: Math.max(1, Math.floor((width + gap) / (minCell + gap)))
    readonly property real cell: (width - gap * (columns - 1)) / columns
    readonly property int total: items ? items.length : 0
    readonly property int shown: expanded ? total : Math.min(total, columns * rows)
    spacing: 12
    visible: total > 0

    Item {
        width: parent.width
        height: 30
        Text {
            anchors.verticalCenter: parent.verticalCenter
            width: parent.width - (more.visible ? more.width + 16 : 0)
            text: shelf.title
            color: Theme.text
            font.pixelSize: 20
            font.weight: Font.Bold
            elide: Text.ElideRight
        }
        Text {
            id: more
            visible: shelf.total > shelf.columns * shelf.rows
            anchors.right: parent.right
            anchors.verticalCenter: parent.verticalCenter
            text: shelf.expanded ? qsTr("Свернуть") : qsTr("Показать все")
            color: moreArea.containsMouse ? Theme.text : Theme.text2
            font.pixelSize: 13
            font.weight: Font.DemiBold
            font.underline: moreArea.containsMouse
            MouseArea {
                id: moreArea
                anchors.fill: parent
                hoverEnabled: true
                cursorShape: Qt.PointingHandCursor
                onClicked: shelf.expanded = !shelf.expanded
            }
        }
    }
    Grid {
        columns: shelf.columns
        spacing: shelf.gap
        Repeater {
            model: shelf.shown
            delegate: MediaCard {
                required property int index
                width: shelf.cell
                height: shelf.cell + 50
                item: shelf.items[index]
                onOpen: shelf.openItem(item)
                onPlay: shelf.playItem(item, index)
            }
        }
    }
}
