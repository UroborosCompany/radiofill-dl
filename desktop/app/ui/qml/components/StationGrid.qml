import QtQuick
import QtQuick.Controls

// Виртуализированная сетка станций на всю страницу
GridView {
    id: grid
    property var stationModel
    property real minCell: 168
    property real gap: 16
    property real sideMargin: 26
    property bool canLoadMore: false
    property bool loading: false
    signal loadMoreRequested()

    model: stationModel
    clip: true
    leftMargin: sideMargin - gap / 2
    rightMargin: sideMargin - gap / 2
    bottomMargin: 24
    readonly property real avail: width - leftMargin - rightMargin
    readonly property int columns: Math.max(1, Math.floor(avail / (minCell + gap)))
    cellWidth: Math.floor(avail / columns)
    cellHeight: cellWidth + 50
    boundsBehavior: Flickable.StopAtBounds
    reuseItems: true
    cacheBuffer: 600
    ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

    delegate: Item {
        required property int index
        required property var model
        width: grid.cellWidth
        height: grid.cellHeight
        StationCard {
            anchors.fill: parent
            anchors.margins: grid.gap / 2
            station: ({ uuid: model.uuid, name: model.name, favicon: model.favicon, subtitle: model.subtitle,
                        metaText: model.metaText, isFav: model.isFav })
            onPlay: Player.playStation(grid.stationModel.get(index))
            onMenu: App.stationMenu(grid.stationModel.get(index))
        }
    }

    onAtYEndChanged: if (atYEnd && canLoadMore && !loading && count > 0) loadMoreRequested()

    footer: Item {
        width: grid.width
        height: grid.loading || grid.canLoadMore ? 64 : 8
        Spinner { anchors.centerIn: parent; visible: grid.loading && grid.count > 0 }
    }
}
