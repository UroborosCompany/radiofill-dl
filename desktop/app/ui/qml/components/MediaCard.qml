import QtQuick
import QtQuick.Controls

// Карточка альбома / плейлиста / исполнителя / трека (как .card в макете)
Item {
    id: root
    property var item: ({})
    readonly property bool isArtist: item.kind === "artist"
    readonly property bool isTrack: item.kind === "track"
    readonly property bool hovered: hov.hovered
    readonly property bool isCurrent: isTrack && Player.isTrack && Player.track.videoId === item.videoId
    signal open()
    signal play()
    HoverHandler { id: hov }

    Rectangle {
        anchors.fill: parent
        radius: 10
        color: root.hovered ? Theme.cardHover : Theme.card
        Behavior on color { ColorAnimation { duration: 150 } }

        Cover {
            id: art
            x: 12; y: 12
            width: parent.width - 24
            height: width
            round: root.isArtist
            source: root.item.cover || root.item.thumb || ""
            fallbackIcon: root.isArtist ? "user" : root.isTrack ? "note" : "disc"
        }
        Text {
            id: title
            anchors { left: parent.left; right: parent.right; top: art.bottom; margins: 12; topMargin: 10 }
            horizontalAlignment: root.isArtist ? Text.AlignHCenter : Text.AlignLeft
            text: root.item.title || ""
            color: Theme.text
            font.pixelSize: 14
            font.weight: Font.DemiBold
            elide: Text.ElideRight
        }
        Text {
            anchors { left: parent.left; right: parent.right; top: title.bottom; leftMargin: 12; rightMargin: 12; topMargin: 2 }
            horizontalAlignment: root.isArtist ? Text.AlignHCenter : Text.AlignLeft
            text: root.isArtist ? (root.item.subtitle || qsTr("Исполнитель"))
                  : root.isTrack ? (root.item.artist || "")
                  : (root.item.subtitle || [root.item.artist, root.item.year].filter(function (x) { return !!x }).join(" · "))
            color: Theme.text2
            font.pixelSize: 12
            elide: Text.ElideRight
        }
        Rectangle {
            id: playBtn
            visible: !root.isArtist
            width: 42; height: 42; radius: 21
            color: Theme.btn
            x: art.x + art.width - width - 8
            y: art.y + art.height - height - 8
            property real lift: (root.hovered || root.isCurrent) ? 0 : 6
            Behavior on lift { NumberAnimation { duration: 160 } }
            transform: Translate { y: playBtn.lift }
            opacity: (root.hovered || root.isCurrent) ? 1 : 0
            Behavior on opacity { NumberAnimation { duration: 160 } }
            Icon {
                anchors.centerIn: parent
                anchors.horizontalCenterOffset: root.isCurrent && Player.isPlaying ? 0 : 1
                name: root.isCurrent && Player.isPlaying ? "pause" : "play"
                size: 16
                color: Theme.btnIcon
            }
            MouseArea {
                anchors.fill: parent
                cursorShape: Qt.PointingHandCursor
                onClicked: root.isCurrent ? Player.toggle() : root.play()
            }
        }
    }
    MouseArea {
        anchors.fill: parent
        z: -1
        acceptedButtons: Qt.LeftButton | Qt.RightButton
        cursorShape: Qt.PointingHandCursor
        onClicked: (m) => {
            if (m.button === Qt.RightButton) {
                if (root.isTrack) App.trackMenu(root.item, {})
                else App.mediaMenu(root.item)
            } else if (root.isTrack) {
                root.isCurrent ? Player.toggle() : root.play()
            } else {
                root.open()
            }
        }
    }
    AppToolTip { visible: root.hovered && title.truncated; text: root.item.title || ""; delay: 800 }
}
