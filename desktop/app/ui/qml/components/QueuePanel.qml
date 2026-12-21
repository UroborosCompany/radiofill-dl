import QtQuick
import QtQuick.Controls

// Очередь воспроизведения: текущий трек, «Далее», перетаскивание, удаление
Popup {
    id: root
    width: 400
    padding: 0
    modal: false
    focus: true
    closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutsideParent
    function toggle() { visible ? close() : open() }
    onOpened: Qt.callLater(function () { list.positionViewAtIndex(Math.max(0, Player.queueIndex), ListView.Beginning) })

    background: Rectangle {
        color: Theme.popup
        radius: 12
        border.color: Theme.line
    }

    contentItem: Item {
        Item {
            id: head
            width: parent.width
            height: 56
            Column {
                anchors { left: parent.left; leftMargin: 18; right: hdrBtns.left; verticalCenter: parent.verticalCenter }
                spacing: 2
                Text { text: qsTr("Очередь"); color: Theme.text; font.pixelSize: 17; font.weight: Font.Bold }
                Text {
                    width: parent.width
                    visible: text !== ""
                    text: Player.queueTitle ? qsTr("Играет из: ") + Player.queueTitle : ""
                    color: Theme.text2
                    font.pixelSize: 12
                    elide: Text.ElideRight
                }
            }
            Row {
                id: hdrBtns
                anchors { right: parent.right; rightMargin: 10; verticalCenter: parent.verticalCenter }
                spacing: 2
                IconButton {
                    icon: "trash"
                    iconSize: 16
                    enabled: list.count > Player.queueIndex + 1
                    tip: qsTr("Очистить «Далее»")
                    onClicked: Player.clearQueue()
                }
                IconButton { icon: "close"; iconSize: 16; tip: qsTr("Закрыть"); onClicked: root.close() }
            }
            Rectangle { anchors.bottom: parent.bottom; width: parent.width; height: 1; color: Theme.line }
        }

        ListView {
            id: list
            anchors { left: parent.left; right: parent.right; top: head.bottom; bottom: parent.bottom; margins: 6 }
            clip: true
            model: Player.queueModel
            boundsBehavior: Flickable.StopAtBounds
            ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }
            property int dragFrom: -1
            property int dragTo: -1

            delegate: Item {
                id: rowItem
                required property int index
                required property var model
                width: list.width - 8
                height: 52
                opacity: model.isPlayed && !model.isCurrent ? 0.55 : 1

                Rectangle {
                    anchors.fill: parent
                    radius: 6
                    color: model.isCurrent ? Theme.hl : (rowArea.containsMouse ? Theme.cardHover : "transparent")
                }
                Rectangle {   // линия, куда встанет перетаскиваемый трек
                    visible: list.dragTo === rowItem.index && list.dragFrom !== rowItem.index
                    width: parent.width; height: 2
                    color: Theme.fill2
                    y: list.dragFrom > rowItem.index ? 0 : parent.height - 2
                }
                Icon {
                    id: grip
                    x: 4
                    anchors.verticalCenter: parent.verticalCenter
                    name: "grip"
                    size: 14
                    color: Theme.dim
                    opacity: rowArea.containsMouse && !model.isCurrent ? 1 : 0
                }
                Cover {
                    id: qc
                    anchors { left: grip.right; leftMargin: 4; verticalCenter: parent.verticalCenter }
                    width: 38; height: 38
                    source: model.thumb || ""
                    EqBars {
                        anchors.centerIn: parent
                        visible: !!rowItem.model.isCurrent && Player.isPlaying
                        running: visible && Player.state === "playing"
                        color: "white"
                        height: 12
                    }
                }
                Column {
                    anchors { left: qc.right; leftMargin: 10; right: qDur.left; rightMargin: 8; verticalCenter: parent.verticalCenter }
                    Text {
                        width: parent.width
                        text: model.title || ""
                        color: model.isCurrent ? Theme.fill2 : Theme.text
                        font.pixelSize: 13
                        font.weight: model.isCurrent ? Font.DemiBold : Font.Normal
                        elide: Text.ElideRight
                    }
                    Text {
                        width: parent.width
                        text: model.artist || ""
                        color: Theme.text2
                        font.pixelSize: 11
                        elide: Text.ElideRight
                    }
                }
                Text {
                    id: qDur
                    anchors { right: rmBtn.left; rightMargin: 4; verticalCenter: parent.verticalCenter }
                    text: model.duration || ""
                    color: Theme.text2
                    font.pixelSize: 12
                }
                IconButton {
                    id: rmBtn
                    anchors { right: parent.right; verticalCenter: parent.verticalCenter }
                    icon: "close"
                    iconSize: 13
                    visible: !model.isCurrent
                    opacity: rowArea.containsMouse || hovered ? 1 : 0
                    tip: qsTr("Убрать из очереди")
                    onClicked: Player.removeFromQueue(rowItem.index)
                }
                MouseArea {
                    id: rowArea
                    anchors.fill: parent
                    z: -1
                    hoverEnabled: true
                    acceptedButtons: Qt.LeftButton | Qt.RightButton
                    cursorShape: list.dragFrom >= 0 ? Qt.ClosedHandCursor : Qt.PointingHandCursor
                    property real pressY: 0
                    property bool wasDrag: false
                    onPressed: (m) => { pressY = m.y; wasDrag = false }
                    onPositionChanged: (m) => {
                        if (!(m.buttons & Qt.LeftButton)) return
                        if (list.dragFrom < 0 && Math.abs(m.y - pressY) > 8) list.dragFrom = rowItem.index
                        if (list.dragFrom >= 0) {
                            var p = mapToItem(list.contentItem, m.x, m.y)
                            list.dragTo = Math.max(0, Math.min(list.count - 1, list.indexAt(10, p.y) >= 0 ? list.indexAt(10, p.y) : list.count - 1))
                        }
                    }
                    onReleased: (m) => {
                        if (list.dragFrom >= 0) {
                            wasDrag = true
                            if (list.dragTo >= 0 && list.dragTo !== list.dragFrom) Player.moveInQueue(list.dragFrom, list.dragTo)
                            list.dragFrom = -1; list.dragTo = -1
                        }
                    }
                    onClicked: (m) => {
                        if (wasDrag) { wasDrag = false; return }
                        if (m.button === Qt.RightButton)
                            App.trackMenu(Player.queueModel.get(rowItem.index), { queuePos: rowItem.index })
                        else if (model.isCurrent) Player.toggle()
                        else Player.playQueueAt(rowItem.index)
                    }
                }
            }

            Text {
                anchors.centerIn: parent
                visible: list.count === 0
                width: parent.width - 40
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.WordWrap
                text: qsTr("Очередь пуста. Включите трек, альбом или плейлист — и он появится здесь.")
                color: Theme.text2
                font.pixelSize: 13
            }
        }
    }
}
