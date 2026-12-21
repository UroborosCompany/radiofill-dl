import QtQuick
import QtQuick.Controls
import "../components"

// Библиотека: «Любимые треки» + свои плейлисты
Flickable {
    id: page
    signal createRequested()
    contentHeight: col.height + 40
    clip: true
    boundsBehavior: Flickable.StopAtBounds
    ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

    readonly property real minCell: 168
    readonly property real gap: 16
    readonly property int columns: Math.max(1, Math.floor((col.width + gap) / (minCell + gap)))
    readonly property real cell: (col.width - gap * (columns - 1)) / columns

    Column {
        id: col
        x: 26
        width: page.width - 52
        spacing: 22

        Item {
            width: parent.width
            height: 44
            PageTitle { anchors.verticalCenter: parent.verticalCenter; text: qsTr("Плейлисты") }
            Row {
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                spacing: 10
                PillButton { icon: "link"; text: qsTr("Импорт по ссылке"); onClicked: importBox.visible = !importBox.visible }
                PillButton { primary: true; icon: "plus"; text: qsTr("Новый плейлист"); onClicked: page.createRequested() }
            }
        }

        Rectangle {
            id: importBox
            visible: false
            width: parent.width
            height: 60
            radius: 12
            color: Theme.card
            Rectangle {
                anchors { left: parent.left; right: impBtn.left; margins: 12; verticalCenter: parent.verticalCenter }
                height: 38; radius: 19
                color: Theme.input
                border.color: impField.activeFocus ? Theme.text2 : Theme.line
                TextField {
                    id: impField
                    anchors { fill: parent; leftMargin: 14; rightMargin: 14 }
                    placeholderText: qsTr("Ссылка на публичный плейлист или альбом YouTube / YouTube Music")
                    placeholderTextColor: Theme.text2
                    color: Theme.text
                    font.pixelSize: 13
                    selectByMouse: true
                    background: Item {}
                    onAccepted: impBtn.go()
                }
            }
            PillButton {
                id: impBtn
                anchors { right: parent.right; rightMargin: 12; verticalCenter: parent.verticalCenter }
                primary: true
                text: qsTr("Открыть")
                function go() {
                    if (YT.openLink(impField.text)) {
                        impField.text = ""
                        importBox.visible = false
                        App.toast(qsTr("Откроется страница плейлиста — нажмите «Сохранить плейлист»"))
                    } else {
                        App.toast(qsTr("Это не похоже на ссылку YouTube"))
                    }
                }
                onClicked: go()
            }
        }

        Grid {
            columns: page.columns
            spacing: page.gap

            // «Любимые треки»
            Item {
                width: page.cell
                height: page.cell + 50
                HoverHandler { id: likedHov }
                Rectangle {
                    anchors.fill: parent
                    radius: 10
                    color: likedHov.hovered ? Theme.cardHover : Theme.card
                    Rectangle {
                        id: likedArt
                        x: 12; y: 12
                        width: parent.width - 24; height: width
                        radius: 4
                        gradient: Gradient {
                            GradientStop { position: 0; color: Theme.fill1 }
                            GradientStop { position: 1; color: Theme.fill2 }
                        }
                        Icon { anchors.centerIn: parent; name: "heartFill"; size: parent.width * 0.32; color: Theme.btnIcon }
                    }
                    Text {
                        id: lt
                        anchors { left: parent.left; right: parent.right; top: likedArt.bottom; margins: 12; topMargin: 10 }
                        text: qsTr("Любимые треки")
                        color: Theme.text
                        font.pixelSize: 14
                        font.weight: Font.DemiBold
                        elide: Text.ElideRight
                    }
                    Text {
                        anchors { left: parent.left; right: parent.right; top: lt.bottom; leftMargin: 12; rightMargin: 12; topMargin: 2 }
                        text: Playlists.likedCount > 0 ? qsTr("Треков: ") + Playlists.likedCount : qsTr("Пока пусто")
                        color: Theme.text2
                        font.pixelSize: 12
                    }
                }
                MouseArea {
                    anchors.fill: parent
                    cursorShape: Qt.PointingHandCursor
                    onClicked: YT.open("liked", "0", "")
                }
                PlayFab {
                    x: likedArt.x + likedArt.width - width - 8
                    y: likedArt.y + likedArt.height - height - 8
                    shown: likedHov.hovered && Playlists.likedCount > 0
                    onClicked: YT.playLocal("0")
                }
            }

            Repeater {
                model: Playlists.playlistsModel
                delegate: Item {
                    id: card
                    required property int index
                    required property var model
                    width: page.cell
                    height: page.cell + 50
                    HoverHandler { id: hov }
                    Rectangle {
                        anchors.fill: parent
                        radius: 10
                        color: hov.hovered ? Theme.cardHover : Theme.card
                        Cover {
                            id: pArt
                            x: 12; y: 12
                            width: parent.width - 24; height: width
                            source: card.model.cover || card.model.thumb || ""
                            fallbackIcon: "list"
                        }
                        Text {
                            id: pt
                            anchors { left: parent.left; right: parent.right; top: pArt.bottom; margins: 12; topMargin: 10 }
                            text: card.model.name
                            color: Theme.text
                            font.pixelSize: 14
                            font.weight: Font.DemiBold
                            elide: Text.ElideRight
                        }
                        Text {
                            anchors { left: parent.left; right: parent.right; top: pt.bottom; leftMargin: 12; rightMargin: 12; topMargin: 2 }
                            text: card.model.subtitle || ""
                            color: Theme.text2
                            font.pixelSize: 12
                            elide: Text.ElideRight
                        }
                    }
                    MouseArea {
                        anchors.fill: parent
                        acceptedButtons: Qt.LeftButton | Qt.RightButton
                        cursorShape: Qt.PointingHandCursor
                        onClicked: (m) => {
                            if (m.button === Qt.RightButton) App.mediaMenu({ kind: "local", id: card.model.id, title: card.model.name })
                            else YT.open("local", String(card.model.id), card.model.name)
                        }
                    }
                    PlayFab {
                        x: pArt.x + pArt.width - width - 8
                        y: pArt.y + pArt.height - height - 8
                        shown: hov.hovered && card.model.count > 0
                        onClicked: YT.playLocal(String(card.model.id))
                    }
                }
            }
        }

        Text {
            visible: Playlists.playlistsModel.count === 0
            width: parent.width
            wrapMode: Text.WordWrap
            text: qsTr("Своих плейлистов пока нет. Создайте плейлист кнопкой «Новый плейлист», сохраните понравившийся альбом ")
                  + qsTr("или импортируйте публичный плейлист YouTube по ссылке.")
            color: Theme.text2
            font.pixelSize: 13
        }
    }
}
