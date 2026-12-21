import QtQuick
import QtQuick.Controls

// Строка видео YouTube (вкладка «Видео YouTube»): превью 16:9 с длительностью / LIVE · название ·
// канал и просмотры · ♡ · «…». Поведение как у TrackRow: клик — играть, правый клик — меню.
Item {
    id: root
    property var track: ({})
    property var menuContext: ({})
    property bool compact: false       // для страницы «Всё» — превью поменьше
    property bool isCurrent: !!track.videoId && Player.isTrack && Player.track.videoId === track.videoId
    signal play()
    height: compact ? 64 : 84

    readonly property bool liked: Playlists.likedRev >= 0 && !!track.videoId && Playlists.isLiked(track.videoId)
    readonly property bool hovered: area.containsMouse || likeBtn.hovered || moreBtn.hovered

    Rectangle {
        anchors.fill: parent
        radius: 8
        color: root.hovered ? Theme.hl : "transparent"
    }

    // превью
    Rectangle {
        id: thumb
        x: 8
        anchors.verticalCenter: parent.verticalCenter
        height: parent.height - 12
        width: Math.round(height * 16 / 9)
        radius: 6
        color: Theme.isDark ? "#2C2E32" : "#D9DBDF"
        clip: true
        Icon { anchors.centerIn: parent; visible: img.status !== Image.Ready; name: "video"; size: 20; color: Theme.dim }
        Image {
            id: img
            anchors.fill: parent
            source: root.track.thumb || ""
            fillMode: Image.PreserveAspectCrop
            asynchronous: true
            cache: true
            sourceSize.width: 320
        }
        // длительность или LIVE
        Rectangle {
            visible: badge.text !== ""
            anchors { right: parent.right; bottom: parent.bottom; margins: 4 }
            width: badge.implicitWidth + 8
            height: 16
            radius: 3
            color: root.track.isLive ? "#CC0000" : "#CC000000"
            Text {
                id: badge
                anchors.centerIn: parent
                text: root.track.isLive ? "● LIVE" : (root.track.duration || "")
                color: "white"
                font.pixelSize: 10
                font.weight: Font.DemiBold
                font.features: { "tnum": 1 }
            }
        }
        // play / пауза / эквалайзер поверх превью
        Rectangle {
            anchors.fill: parent
            visible: root.hovered || root.isCurrent
            color: "#80000000"
            Icon {
                anchors.centerIn: parent
                visible: root.hovered || !Player.isPlaying
                name: root.isCurrent && Player.isPlaying ? "pause" : "play"
                size: 20
                color: "white"
            }
            EqBars {
                anchors.centerIn: parent
                visible: !root.hovered && root.isCurrent && Player.isPlaying
                running: visible && Player.state === "playing"
                color: "white"
                height: 14
            }
        }
    }

    Column {
        id: titles
        anchors { left: thumb.right; leftMargin: 14; right: likeBtn.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
        spacing: 3
        Text {
            width: parent.width
            text: root.track.title || ""
            color: root.isCurrent ? Theme.fill2 : Theme.text
            font.pixelSize: 14
            font.weight: root.isCurrent ? Font.DemiBold : Font.Medium
            elide: Text.ElideRight
            maximumLineCount: root.compact ? 1 : 2
            wrapMode: root.compact ? Text.NoWrap : Text.Wrap
        }
        Text {
            width: parent.width
            text: [root.track.artist, root.track.info, root.track.isShort ? "Shorts" : ""]
                  .filter(function (x) { return !!x }).join(" · ")
            color: Theme.text2
            font.pixelSize: 12
            elide: Text.ElideRight
            visible: text !== ""
        }
    }

    IconButton {
        id: likeBtn
        anchors { right: moreBtn.left; rightMargin: 4; verticalCenter: parent.verticalCenter }
        icon: root.liked ? "heartFill" : "heart"
        iconSize: 16
        opacity: root.liked || root.hovered ? 1 : 0
        iconColor: root.liked ? Theme.fill2 : (hovered ? Theme.text : Theme.text2)
        tip: root.liked ? qsTr("Убрать из «Любимые треки»") : qsTr("Добавить в «Любимые треки»")
        onClicked: Playlists.toggleLike(root.track)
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
