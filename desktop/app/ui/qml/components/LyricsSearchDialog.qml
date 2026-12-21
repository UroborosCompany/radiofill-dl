import QtQuick
import QtQuick.Controls

// «Найти текст вручную»: поиск в LRCLIB и выбор варианта. Выбранный текст запоминается для песни.
Popup {
    id: dlg
    function show() {
        field.text = Lyrics.defaultQuery
        open()
        field.selectAll()
        field.forceActiveFocus()
        if (field.text) Lyrics.search(field.text)
    }

    parent: Overlay.overlay
    anchors.centerIn: parent
    width: Math.min(620, (parent ? parent.width : 700) - 80)
    height: Math.min(560, (parent ? parent.height : 600) - 80)
    modal: true
    focus: true
    padding: 20
    closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutside
    Overlay.modal: Rectangle { color: "#66000000" }
    background: Rectangle { color: Theme.popup; radius: 14; border.color: Theme.line }

    contentItem: Item {
        Text {
            id: ttl
            text: qsTr("Найти текст вручную")
            color: Theme.text
            font.pixelSize: 16
            font.weight: Font.Bold
        }
        Text {
            id: sub
            anchors { top: ttl.bottom; topMargin: 4; left: parent.left; right: parent.right }
            text: qsTr("Поиск по базе LRCLIB. Выбранный вариант запомнится для этой песни.")
                  + (Player.isTrack && Player.duration > 0 ? qsTr(" Длительность трека: ") + Math.floor(Player.duration / 60) + ":"
                     + ("0" + Math.floor(Player.duration % 60)).slice(-2) + "." : "")
            color: Theme.text2
            font.pixelSize: 12
            wrapMode: Text.WordWrap
        }
        Row {
            id: bar
            anchors { top: sub.bottom; topMargin: 12; left: parent.left; right: parent.right }
            spacing: 8
            TextField {
                id: field
                width: bar.width - goBtn.width - bar.spacing
                color: Theme.text
                placeholderText: qsTr("Исполнитель и название")
                placeholderTextColor: Theme.text2
                font.pixelSize: 14
                selectByMouse: true
                background: Rectangle { radius: 8; color: Theme.input; border.color: field.activeFocus ? Theme.text2 : Theme.line }
                onAccepted: Lyrics.search(text)
            }
            PillButton { id: goBtn; text: qsTr("Найти"); primary: true; onClicked: Lyrics.search(field.text) }
        }
        ListView {
            id: list
            anchors { top: bar.bottom; topMargin: 12; left: parent.left; right: parent.right; bottom: foot.top; bottomMargin: 10 }
            clip: true
            model: Lyrics.candidates
            spacing: 2
            ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }
            delegate: Rectangle {
                id: row
                required property var modelData
                width: list.width
                height: 58
                radius: 8
                color: ra.containsMouse ? Theme.cardHover : "transparent"
                Column {
                    anchors { left: parent.left; leftMargin: 12; right: badges.left; rightMargin: 10; verticalCenter: parent.verticalCenter }
                    spacing: 3
                    Text {
                        width: parent.width
                        text: row.modelData.title + "  —  " + row.modelData.artist
                        color: Theme.text
                        font.pixelSize: 13
                        font.weight: Font.DemiBold
                        elide: Text.ElideRight
                    }
                    Text {
                        width: parent.width
                        text: [row.modelData.album, row.modelData.preview ? "«" + row.modelData.preview + "»" : ""]
                              .filter(function (x) { return !!x }).join(" · ")
                        color: Theme.text2
                        font.pixelSize: 12
                        elide: Text.ElideRight
                    }
                }
                Row {
                    id: badges
                    anchors { right: parent.right; rightMargin: 12; verticalCenter: parent.verticalCenter }
                    spacing: 6
                    Repeater {
                        model: [row.modelData.wordSync ? qsTr("по словам") : row.modelData.synced ? qsTr("синхр.") : row.modelData.instrumental ? qsTr("без слов") : qsTr("текст"),
                                row.modelData.durationText]
                        delegate: Rectangle {
                            required property var modelData
                            required property int index
                            visible: modelData !== ""
                            height: 22
                            width: bt.implicitWidth + 14
                            radius: 6
                            color: index === 1 && row.modelData.durationMatch ? Theme.hl : "transparent"
                            border.color: Theme.line
                            Text {
                                id: bt
                                anchors.centerIn: parent
                                text: parent.modelData
                                color: index === 0 && (row.modelData.synced) ? Theme.text : Theme.text2
                                font.pixelSize: 11
                                font.weight: Font.DemiBold
                            }
                        }
                    }
                }
                MouseArea {
                    id: ra
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: { Lyrics.choose(row.modelData.id); dlg.close() }
                }
            }
            Text {
                anchors.centerIn: parent
                width: parent.width - 40
                horizontalAlignment: Text.AlignHCenter
                wrapMode: Text.WordWrap
                visible: list.count === 0
                text: Lyrics.searching ? qsTr("Ищем…") : (Lyrics.searchError || qsTr("Введите исполнителя и название песни"))
                color: Theme.text2
                font.pixelSize: 13
            }
        }
        Row {
            id: foot
            anchors { right: parent.right; bottom: parent.bottom }
            spacing: 8
            PillButton { text: qsTr("Открыть свой файл .lrc…"); onClicked: { dlg.close(); Lyrics.loadFile() } }
            PillButton { text: qsTr("Закрыть"); onClicked: dlg.close() }
        }
    }
}
