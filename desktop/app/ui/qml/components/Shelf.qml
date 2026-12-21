import QtQuick
import QtQuick.Controls

// Полка на главной: заголовок + один-два ряда карточек
Column {
    id: shelf
    property string title: ""
    property var stationModel
    property int rows: 1
    property real minCell: 168
    property real gap: 16
    property bool loading: false
    property string moreText: qsTr("Показать все")
    property bool showMore: true
    signal moreClicked()

    readonly property int columns: Math.max(1, Math.floor((width + gap) / (minCell + gap)))
    readonly property real cell: (width - gap * (columns - 1)) / columns
    readonly property int shown: stationModel ? Math.min(stationModel.count, columns * rows) : 0
    spacing: 12
    visible: loading || shown > 0

    Item {
        width: parent.width
        height: 30
        Text {
            anchors.verticalCenter: parent.verticalCenter
            text: shelf.title
            color: Theme.text
            font.pixelSize: 20
            font.weight: Font.Bold
        }
        Text {
            id: more
            visible: shelf.showMore && shelf.stationModel && shelf.stationModel.count > shelf.shown
            anchors.right: parent.right
            anchors.verticalCenter: parent.verticalCenter
            text: shelf.moreText
            color: moreArea.containsMouse ? Theme.text : Theme.text2
            font.pixelSize: 13
            font.weight: Font.DemiBold
            font.underline: moreArea.containsMouse
            MouseArea {
                id: moreArea
                anchors.fill: parent
                hoverEnabled: true
                cursorShape: Qt.PointingHandCursor
                onClicked: shelf.moreClicked()
            }
        }
    }

    Item {
        width: parent.width
        height: shelf.shown > 0 ? grid.height : (shelf.loading ? shelf.cell + 50 : 0)
        Spinner { anchors.centerIn: parent; visible: shelf.loading && shelf.shown === 0 }
        Grid {
            id: grid
            columns: shelf.columns
            spacing: shelf.gap
            Repeater {
                model: shelf.stationModel
                delegate: StationCard {
                    required property int index
                    required property var model
                    visible: index < shelf.shown
                    width: shelf.cell
                    height: visible ? shelf.cell + 50 : 0
                    station: ({ uuid: model.uuid, name: model.name, favicon: model.favicon, subtitle: model.subtitle,
                                metaText: model.metaText, isFav: model.isFav })
                    onPlay: Player.playStation(shelf.stationModel.get(index))
                    onMenu: App.stationMenu(shelf.stationModel.get(index))
                }
            }
        }
    }
}
