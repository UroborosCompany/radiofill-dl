import QtQuick
import QtQuick.Controls

// Правая панель «Сейчас играет»: обложка, станция, недавно в эфире
Rectangle {
    id: panel
    color: Theme.panel
    signal closeRequested()
    readonly property var st: Player.station

    Flickable {
        anchors.fill: parent
        visible: !Player.isTrack
        contentHeight: col.height + 36
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

        Column {
            id: col
            x: 14; y: 18
            width: panel.width - 28
            spacing: 0

            Item {
                width: parent.width
                height: 28
                Text {
                    anchors.verticalCenter: parent.verticalCenter
                    text: qsTr("Сейчас играет")
                    color: Theme.text
                    font.pixelSize: 14
                    font.weight: Font.Bold
                }
                IconButton {
                    anchors.right: parent.right
                    anchors.verticalCenter: parent.verticalCenter
                    icon: "close"; iconSize: 15
                    tip: qsTr("Скрыть панель")
                    onClicked: panel.closeRequested()
                }
            }
            Item { width: 1; height: 10 }

            StationArt {
                width: parent.width
                height: width
                radius: 10
                name: panel.st.name || ""
                favicon: panel.st.favicon || ""
                visible: Player.hasStation
            }
            Rectangle {
                visible: !Player.hasStation
                width: parent.width
                height: width
                radius: 10
                color: Theme.card
                Icon { anchors.centerIn: parent; name: "radio"; size: 64; color: Theme.dim }
            }
            Item { width: 1; height: 12 }

            Text {
                width: parent.width
                text: Player.hasStation ? (panel.st.name || "") : qsTr("Ничего не играет")
                color: Theme.text
                font.pixelSize: 17
                font.weight: Font.Bold
                wrapMode: Text.WordWrap
                maximumLineCount: 2
                elide: Text.ElideRight
            }
            Text {
                width: parent.width
                topPadding: 4
                text: {
                    if (!Player.hasStation) return qsTr("Найдите станцию через поиск или раздел «Радио»")
                    var parts = []
                    var c = Player.codec || panel.st.codec || ""
                    var b = Player.bitrate || panel.st.bitrate || 0
                    if (c) parts.push(c)
                    if (b) parts.push(b + qsTr(" кбит/с"))
                    if (panel.st.country) parts.push(panel.st.country)
                    return parts.join(" · ")
                }
                color: Theme.text2
                font.pixelSize: 12
                wrapMode: Text.WordWrap
            }
            Text {
                visible: Player.hasStation && (panel.st.tagsText || "") !== ""
                width: parent.width
                topPadding: 2
                text: panel.st.tagsText || ""
                color: Theme.text2
                font.pixelSize: 12
                elide: Text.ElideRight
            }

            Item { width: 1; height: Player.hasSong ? 12 : 0 }
            // текущая песня
            Rectangle {
                visible: Player.hasSong
                width: parent.width
                height: visible ? songCol.implicitHeight + 20 : 0
                radius: 10
                color: Theme.card
                y: 0
                Column {
                    id: songCol
                    anchors { left: parent.left; right: parent.right; verticalCenter: parent.verticalCenter; margins: 12 }
                    spacing: 2
                    Text { text: Player.songRecognized ? qsTr("В эфире · узнано по звуку") : qsTr("В эфире"); color: Theme.text2; font.pixelSize: 11 }
                    Text { width: parent.width - 30; text: Player.songTitle; color: Theme.text; font.pixelSize: 14; font.weight: Font.DemiBold; wrapMode: Text.WordWrap }
                    Text { width: parent.width; visible: text !== ""; text: Player.songArtist; color: Theme.text2; font.pixelSize: 12; wrapMode: Text.WordWrap }
                    Item { width: 1; height: 6 }
                    PillButton {
                        icon: "yt"
                        text: qsTr("Включить на YouTube")
                        implicitHeight: 30
                        onClicked: Heard.playCurrent()
                    }
                }
                IconButton {
                    anchors { right: parent.right; top: parent.top; margins: 4 }
                    icon: Heard.currentStarred ? "starFill" : "star"
                    iconColor: Heard.currentStarred ? Theme.text : (hovered ? Theme.text : Theme.text2)
                    tip: Heard.currentStarred ? qsTr("Убрать из «Услышано на радио»") : qsTr("В «Услышано на радио» (Ctrl+B)")
                    onClicked: Heard.toggleCurrent()
                }
            }

            // «Что это за песня?» — станция не передаёт название
            Item { width: 1; height: Player.hasStation && !Player.hasSong ? 12 : 0 }
            Rectangle {
                visible: Player.hasStation && !Player.hasSong
                width: parent.width
                height: visible ? idCol.implicitHeight + 24 : 0
                radius: 10
                color: Theme.card
                Column {
                    id: idCol
                    anchors { left: parent.left; right: parent.right; verticalCenter: parent.verticalCenter; margins: 12 }
                    spacing: 8
                    Text {
                        width: parent.width
                        text: qsTr("Станция не сообщает, что сейчас играет. Программа может узнать песню по звуку.")
                        color: Theme.text2
                        font.pixelSize: 12
                        wrapMode: Text.WordWrap
                    }
                    PillButton {
                        objectName: "identifyPanel"
                        icon: "identify"
                        text: Recognize.busy ? qsTr("Слушаем…") : qsTr("Что это за песня?")
                        implicitHeight: 30
                        onClicked: Recognize.busy ? Recognize.stop() : Recognize.start()
                    }
                }
            }

            // действия
            Row {
                visible: Player.hasStation
                topPadding: 14
                spacing: 4
                IconButton {
                    icon: Player.isFavorite ? "heartFill" : "heart"
                    iconColor: Player.isFavorite ? Theme.text : (hovered ? Theme.text : Theme.text2)
                    tip: Player.isFavorite ? qsTr("Убрать из «Мои станции»") : qsTr("Добавить в «Мои станции»")
                    onClicked: Player.toggleFavorite()
                }
                IconButton {
                    icon: "globe"
                    enabled: (panel.st.homepage || "") !== ""
                    tip: qsTr("Сайт станции")
                    onClicked: App.openUrl(panel.st.homepage)
                }
                IconButton {
                    icon: "thumb"
                    enabled: (panel.st.uuid || "") !== ""
                    tip: qsTr("Проголосовать за станцию на radio-browser.info")
                    onClicked: Radio.vote(panel.st.uuid)
                }
                IconButton {
                    icon: "identify"
                    tip: qsTr("Что это за песня? Узнать по звуку (Ctrl+I)")
                    onClicked: Recognize.busy ? Recognize.stop() : Recognize.start()
                }
                IconButton {
                    icon: "copy"
                    tip: Player.hasSong ? qsTr("Копировать название песни") : qsTr("Копировать ссылку на поток")
                    onClicked: App.copyText(Player.hasSong
                                            ? (Player.songArtist ? Player.songArtist + " — " : "") + Player.songTitle
                                            : panel.st.url)
                }
            }

            Text {
                visible: Player.hasStation
                topPadding: 20
                bottomPadding: 6
                text: qsTr("Недавно в эфире")
                color: Theme.text
                font.pixelSize: 14
                font.weight: Font.Bold
            }
            Text {
                visible: Player.hasStation && Player.recentSongsModel.count === 0
                width: parent.width
                text: qsTr("Станция пока не передавала названия песен.")
                color: Theme.text2
                font.pixelSize: 12
                wrapMode: Text.WordWrap
            }
            Repeater {
                model: Player.recentSongsModel
                delegate: Item {
                    required property var model
                    width: col.width
                    height: rowText.implicitHeight + 14
                    Row {
                        id: rowText
                        anchors.verticalCenter: parent.verticalCenter
                        width: parent.width
                        spacing: 8
                        Text { text: model.time; color: Theme.text2; font.pixelSize: 12; font.features: { "tnum": 1 } }
                        Text {
                            width: parent.width - 48
                            readonly property string t: "<font color=\"" + Theme.text + "\"><b>" + model.title.replace(/</g, "&lt;") + "</b></font>"
                            text: model.artist ? t + "<br/>" + model.artist.replace(/</g, "&lt;") : t
                            textFormat: Text.StyledText
                            color: Theme.text2
                                            font.pixelSize: 13
                            wrapMode: Text.WordWrap
                        }
                    }
                    Rectangle { anchors.bottom: parent.bottom; width: parent.width; height: 1; color: Theme.line }
                    MouseArea {
                        anchors.fill: parent
                        acceptedButtons: Qt.RightButton
                        onClicked: App.songMenu({ artist: model.artist, title: model.title, text: model.text,
                                                  station: panel.st.name || "", stationUuid: panel.st.uuid || "" })
                    }
                }
            }
        }
    }

    // ---------- YouTube: трек, действия, «Далее в очереди» ----------
    Flickable {
        anchors.fill: parent
        visible: Player.isTrack
        contentHeight: ytCol.height + 36
        clip: true
        boundsBehavior: Flickable.StopAtBounds
        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

        Column {
            id: ytCol
            x: 14; y: 18
            width: panel.width - 28
            spacing: 0
            Item {
                width: parent.width
                height: 28
                Text {
                    anchors.verticalCenter: parent.verticalCenter
                    width: parent.width - 40
                    text: Player.queueTitle || qsTr("Сейчас играет")
                    color: Theme.text
                    font.pixelSize: 14
                    font.weight: Font.Bold
                    elide: Text.ElideRight
                }
                IconButton {
                    anchors.right: parent.right
                    anchors.verticalCenter: parent.verticalCenter
                    icon: "close"; iconSize: 15
                    tip: qsTr("Скрыть панель")
                    onClicked: panel.closeRequested()
                }
            }
            Item { width: 1; height: 10 }
            Cover {
                width: parent.width
                height: width
                radius: 10
                source: Player.track.cover || Player.track.thumb || ""
            }
            Item { width: 1; height: 12 }
            Text {
                width: parent.width
                text: Player.track.title || ""
                color: Theme.text
                font.pixelSize: 17
                font.weight: Font.Bold
                wrapMode: Text.WordWrap
                maximumLineCount: 3
                elide: Text.ElideRight
            }
            Text {
                width: parent.width
                topPadding: 4
                text: Player.track.artist || ""
                color: rpArt.containsMouse && Player.track.artistId ? Theme.text : Theme.text2
                font.pixelSize: 13
                font.underline: rpArt.containsMouse && !!Player.track.artistId
                wrapMode: Text.WordWrap
                MouseArea {
                    id: rpArt
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: if (Player.track.artistId) YT.open("artist", Player.track.artistId, Player.track.artist || "")
                }
            }
            Text {
                visible: !!Player.track.album
                width: parent.width
                topPadding: 2
                text: qsTr("Альбом: ") + (Player.track.album || "")
                color: rpAlb.containsMouse && Player.track.albumId ? Theme.text : Theme.text2
                font.pixelSize: 12
                elide: Text.ElideRight
                MouseArea {
                    id: rpAlb
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: if (Player.track.albumId) YT.open("album", Player.track.albumId, Player.track.album || "")
                }
            }
            Text {
                width: parent.width
                topPadding: 2
                visible: !!(Player.codec || Player.bitrate)
                text: [Player.codec, Player.bitrate ? Player.bitrate + qsTr(" кбит/с") : ""].filter(function (x) { return !!x }).join(" · ")
                color: Theme.dim
                font.pixelSize: 11
            }
            Row {
                topPadding: 12
                spacing: 4
                visible: !Player.track.local
                IconButton {
                    icon: Player.isLiked ? "heartFill" : "heart"
                    iconColor: Player.isLiked ? Theme.fill2 : (hovered ? Theme.text : Theme.text2)
                    tip: Player.isLiked ? qsTr("Убрать из «Любимые треки»") : qsTr("Добавить в «Любимые треки»")
                    onClicked: Player.toggleLike()
                }
                IconButton { icon: "mix"; tip: qsTr("Микс по этому треку"); onClicked: YT.startMix(Player.track) }
                IconButton { icon: "playlistAdd"; tip: qsTr("Добавить в плейлист…"); onClicked: App.trackMenu(Player.track, { fromPlayer: true }) }
                IconButton { icon: "copy"; tip: qsTr("Копировать ссылку"); onClicked: App.copyText("https://music.youtube.com/watch?v=" + Player.track.videoId) }
            }
            Row {
                // запись эфира с диска
                topPadding: 12
                spacing: 4
                visible: !!Player.track.local
                IconButton {
                    visible: Player.track.album !== qsTr("Запись эфира")
                    icon: "yt"; tip: qsTr("Найти и включить на YouTube")
                    onClicked: Heard.play(Player.track.artist, Player.track.title)
                }
                IconButton { icon: "folder"; tip: qsTr("Показать в папке"); onClicked: Rec.openFolder(parseInt(String(Player.track.videoId).replace("rec:", ""))) }
                IconButton { icon: "recdisk"; tip: qsTr("Открыть «Записи»"); onClicked: App.openPage("recordings") }
            }
            Item { width: 1; height: 10; visible: !!Player.returnStation.url }
            PillButton {
                visible: !!Player.returnStation.url
                maxWidth: parent.width
                icon: "radio"
                text: qsTr("Вернуться на «%1»").arg(Player.returnStation.name || qsTr("радио"))
                onClicked: Player.returnToRadio()
            }
            Text {
                visible: !!Player.returnStation.url && !!Player.returnStation.autoReturn
                width: parent.width
                topPadding: 4
                text: Settings.returnToRadio ? qsTr("Когда трек закончится, радио включится само") : qsTr("Автовозврат на радио выключен в настройках")
                color: Theme.text2
                font.pixelSize: 11
                wrapMode: Text.WordWrap
            }

            Text {
                topPadding: 20
                bottomPadding: 6
                text: qsTr("Далее в очереди")
                color: Theme.text
                font.pixelSize: 14
                font.weight: Font.Bold
            }
            Text {
                visible: !Player.hasNext
                width: parent.width
                text: Settings.endlessMix ? qsTr("Очередь заканчивается — дальше будут похожие треки (бесконечный микс).")
                                          : qsTr("Это последний трек в очереди.")
                color: Theme.text2
                font.pixelSize: 12
                wrapMode: Text.WordWrap
            }
            Repeater {
                model: Player.queueModel
                delegate: Item {
                    required property int index
                    required property var model
                    readonly property bool shown: index > Player.queueIndex && index <= Player.queueIndex + 6
                    visible: shown
                    width: ytCol.width
                    height: shown ? 48 : 0
                    Rectangle { anchors.fill: parent; radius: 6; color: nqa.containsMouse ? Theme.hl : "transparent" }
                    Cover { id: nqc; x: 4; anchors.verticalCenter: parent.verticalCenter; width: 36; height: 36; source: model.thumb || "" }
                    Column {
                        anchors { left: nqc.right; leftMargin: 10; right: parent.right; rightMargin: 4; verticalCenter: parent.verticalCenter }
                        Text { width: parent.width; text: model.title || ""; color: Theme.text; font.pixelSize: 13; elide: Text.ElideRight }
                        Text { width: parent.width; text: model.artist || ""; color: Theme.text2; font.pixelSize: 11; elide: Text.ElideRight }
                    }
                    MouseArea {
                        id: nqa
                        anchors.fill: parent
                        hoverEnabled: true
                        cursorShape: Qt.PointingHandCursor
                        acceptedButtons: Qt.LeftButton | Qt.RightButton
                        onClicked: (m) => m.button === Qt.RightButton
                                   ? App.trackMenu(Player.queueModel.get(index), { queuePos: index })
                                   : Player.playQueueAt(index)
                    }
                }
            }
        }
    }
}
