import QtQuick
import QtQuick.Controls

// Строка трека: № / эквалайзер · обложка · название и исполнитель · альбом · ♡ · длительность · «…»
Item {
    id: root
    property var track: ({})
    property int number: 0             // 0 — без номера
    property bool showCover: true
    property bool showAlbum: true
    property var menuContext: ({})
    property bool isCurrent: !!track.videoId && Player.isTrack && Player.track.videoId === track.videoId
    property bool dimmed: false
    signal play()
    height: 56

    readonly property bool liked: Playlists.likedRev >= 0 && !!track.videoId && Playlists.isLiked(track.videoId)
    readonly property bool hovered: area.containsMouse || likeBtn.hovered || moreBtn.hovered

    Rectangle {
        anchors.fill: parent
        radius: 6
        color: root.hovered ? Theme.hl : "transparent"
    }

    // номер / play / эквалайзер
    Item {
        id: numBox
        x: 8
        width: root.number > 0 ? 30 : 0
        visible: root.number > 0
        height: parent.height
        Text {
            anchors.centerIn: parent
            visible: !root.hovered && !(root.isCurrent && Player.isPlaying)
            text: root.number
            color: root.isCurrent ? Theme.text : Theme.text2
            font.pixelSize: 14
            font.features: { "tnum": 1 }
        }
        Icon {
            anchors.centerIn: parent
            visible: root.hovered
            name: root.isCurrent && Player.isPlaying ? "pause" : "play"
            size: 14
            color: Theme.text
        }
        EqBars {
            anchors.centerIn: parent
            visible: !root.hovered && root.isCurrent && Player.isPlaying
            running: visible && Player.state === "playing"
            height: 12
        }
    }

    Cover {
        id: cover
        visible: root.showCover
        anchors.left: numBox.right
        anchors.leftMargin: root.number > 0 ? 8 : 8
        anchors.verticalCenter: parent.verticalCenter
        width: root.showCover ? 40 : 0
        height: 40
        source: root.track.thumb || ""
        Rectangle {
            anchors.fill: parent
            visible: root.number === 0 && (root.hovered || root.isCurrent)
            color: "#80000000"
            Icon {
                anchors.centerIn: parent
                visible: root.hovered || !Player.isPlaying
                name: root.isCurrent && Player.isPlaying ? "pause" : "play"
                size: 16
                color: "white"
            }
            EqBars {
                anchors.centerIn: parent
                visible: !root.hovered && root.isCurrent && Player.isPlaying
                running: visible && Player.state === "playing"
                color: "white"
                height: 12
            }
        }
    }

    Column {
        id: titles
        anchors { left: cover.right; leftMargin: 12; verticalCenter: parent.verticalCenter }
        width: (root.showAlbum && root.width > 640 ? (root.width - x - 150) * 0.58 : root.width - x - 150)
        spacing: 2
        Row {
            width: parent.width
            spacing: 6
            Text {
                width: Math.min(implicitWidth, parent.width - (expl.visible ? expl.width + 6 : 0))
                text: root.track.title || ""
                color: root.isCurrent ? Theme.fill2 : (root.dimmed ? Theme.text2 : Theme.text)
                font.pixelSize: 14
                font.weight: root.isCurrent ? Font.DemiBold : Font.Medium
                elide: Text.ElideRight
            }
            Rectangle {
                id: expl
                visible: !!root.track.explicit
                width: 14; height: 14; radius: 2
                anchors.verticalCenter: parent.verticalCenter
                color: Theme.text2
                Text { anchors.centerIn: parent; text: "E"; font.pixelSize: 9; font.bold: true; color: Theme.bg2 }
            }
        }
        Text {
            width: parent.width
            text: [root.track.artist, root.track.isVideo ? qsTr("видео") : ""].filter(function (x) { return !!x }).join(" · ")
            color: Theme.text2
            font.pixelSize: 12
            elide: Text.ElideRight
            visible: text !== ""
        }
    }

    Text {
        visible: root.showAlbum && root.width > 640
        anchors { left: titles.right; leftMargin: 16; right: likeBtn.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
        text: root.track.album || ""
        color: Theme.text2
        font.pixelSize: 13
        elide: Text.ElideRight
    }

    IconButton {
        id: likeBtn
        anchors { right: durText.left; rightMargin: 8; verticalCenter: parent.verticalCenter }
        icon: root.liked ? "heartFill" : "heart"
        iconSize: 16
        opacity: root.liked || root.hovered ? 1 : 0
        iconColor: root.liked ? Theme.fill2 : (hovered ? Theme.text : Theme.text2)
        tip: root.liked ? qsTr("Убрать из «Любимые треки»") : qsTr("Добавить в «Любимые треки»")
        onClicked: Playlists.toggleLike(root.track)
    }
    Text {
        id: durText
        anchors { right: moreBtn.left; rightMargin: 6; verticalCenter: parent.verticalCenter }
        width: 44
        horizontalAlignment: Text.AlignRight
        text: root.track.duration || ""
        color: Theme.text2
        font.pixelSize: 13
        font.features: { "tnum": 1 }
    }
    IconButton {
        id: moreBtn
        anchors { right: parent.right; rightMargin: 6; verticalCenter: parent.verticalCenter }
        icon: "more"
        iconSize: 16
        opacity: root.hovered ? 1 : 0
        tip: qsTr("Ещё")
        onClicked: App.trackMenu(root.track, root.menuContext)
    }

    MouseArea {
        id: area
        anchors.fill: parent
        z: -1
        hoverEnabled: true
        acceptedButtons: Qt.LeftButton | Qt.RightButton
        onClicked: (m) => {
            if (m.button === Qt.RightButton) App.trackMenu(root.track, root.menuContext)
            else if (root.isCurrent) Player.toggle()
            else root.play()
        }
    }
}
