import QtQuick
import QtQuick.Controls

// Нижняя панель плеера (footer в макете)
Rectangle {
    id: bar
    color: Theme.bar
    height: 92
    signal openStage(string what, int stage)
    signal recMenuRequested()
    signal toggleRightPanel()
    signal toggleEq()
    signal toggleQueue()
    signal toggleLyrics()
    signal openAlarms()
    property bool queueOpen: false
    property bool lyricsOpen: false
    property alias eqButton: eqBtn
    property alias queueButton: queueBtn

    Rectangle { anchors.top: parent.top; width: parent.width; height: 1; color: Theme.line }

    readonly property real unit: (width - 36) / 3.4
    readonly property var st: Player.station
    readonly property bool yt: Player.isTrack
    readonly property var tr: Player.track
    readonly property bool radioShown: !yt && Player.hasStation

    // ---------- слева: что играет ----------
    Item {
        id: left
        x: 18
        width: bar.unit
        height: parent.height
        StationArt {
            id: cover
            width: 56; height: 56
            radius: 6
            anchors.verticalCenter: parent.verticalCenter
            name: bar.st.name || ""
            favicon: bar.st.favicon || ""
            visible: bar.radioShown
            MouseArea {
                anchors.fill: parent
                cursorShape: Qt.PointingHandCursor
                acceptedButtons: Qt.LeftButton | Qt.RightButton
                onClicked: (m) => m.button === Qt.RightButton ? App.stationMenu(Player.station) : bar.toggleLyrics()
            }
        }
        Column {
            anchors { left: cover.right; leftMargin: 12; right: idBtn.left; rightMargin: 4; verticalCenter: parent.verticalCenter }
            spacing: 3
            visible: bar.radioShown
            Text {
                id: radioTitle
                width: parent.width
                text: Player.hasSong ? Player.songTitle : (bar.st.name || "")
                color: Theme.text
                font.pixelSize: 14
                font.weight: Font.DemiBold
                elide: Text.ElideRight
                AppToolTip { visible: tArea.containsMouse && radioTitle.truncated; text: radioTitle.text; delay: 500 }
                MouseArea { id: tArea; anchors.fill: parent; hoverEnabled: true; acceptedButtons: Qt.NoButton }
            }
            Text {
                width: parent.width
                text: {
                    if (Player.statusText) return Player.statusText + (Player.hasSong ? "" : "")
                    if (Player.hasSong) return [Player.songArtist, bar.st.name].filter(function (x) { return !!x }).join(" · ")
                    return bar.st.subtitle || bar.st.metaText || qsTr("Радио")
                }
                color: Player.state === "error" ? Theme.red : Theme.text2
                font.pixelSize: 12
                elide: Text.ElideRight
            }
        }
        IconButton {
            id: idBtn
            objectName: "identifyButton"
            visible: bar.radioShown
            anchors.right: favBtn.left
            anchors.verticalCenter: parent.verticalCenter
            icon: Recognize.busy ? "loader" : "identify"
            active: Recognize.busy
            showDot: false
            tip: Player.hasSong ? qsTr("Что это за песня? Узнать по звуку (Ctrl+I) — если название в эфире неверное")
                                : qsTr("Что это за песня? Узнать по звуку (Ctrl+I)")
            onClicked: Recognize.busy ? Recognize.stop() : Recognize.start()
            RotationAnimator on rotation {
                from: 0; to: 360; duration: 900; loops: Animation.Infinite
                running: Recognize.busy
                onRunningChanged: if (!running) idBtn.rotation = 0
            }
        }
        IconButton {
            id: favBtn
            visible: bar.radioShown
            anchors.right: starBtn.left
            anchors.verticalCenter: parent.verticalCenter
            icon: Player.isFavorite ? "heartFill" : "heart"
            iconColor: Player.isFavorite ? Theme.text : (hovered ? Theme.text : Theme.text2)
            tip: Player.isFavorite ? qsTr("Убрать из «Мои станции»") : qsTr("Добавить в «Мои станции»")
            onClicked: Player.toggleFavorite()
        }
        IconButton {
            id: starBtn
            visible: bar.radioShown
            anchors.right: parent.right
            anchors.verticalCenter: parent.verticalCenter
            icon: Heard.currentStarred ? "starFill" : "star"
            iconColor: Heard.currentStarred ? Theme.text : (hovered ? Theme.text : Theme.text2)
            tip: Heard.currentStarred ? qsTr("Убрать из «Услышано на радио» (Ctrl+B)")
                                      : qsTr("Отметить песню — сохранится в «Услышано на радио» (Ctrl+B)")
            enabled: Player.hasSong
            onClicked: Heard.toggleCurrent()
        }
        // ---------- YouTube: обложка, название, исполнитель, ♡ ----------
        Cover {
            id: ytCover
            visible: bar.yt
            width: 56; height: 56
            anchors.verticalCenter: parent.verticalCenter
            source: bar.tr.thumb || ""
            MouseArea {
                anchors.fill: parent
                cursorShape: Qt.PointingHandCursor
                acceptedButtons: Qt.LeftButton | Qt.RightButton
                onClicked: (m) => m.button === Qt.RightButton ? App.trackMenu(Player.track, { fromPlayer: true }) : bar.toggleLyrics()
            }
        }
        Column {
            visible: bar.yt
            anchors { left: ytCover.right; leftMargin: 12; right: backBtn.visible ? backBtn.left : likeBtn.left; rightMargin: 6; verticalCenter: parent.verticalCenter }
            spacing: 3
            Text {
                id: ytTitle
                width: parent.width
                text: bar.tr.title || ""
                color: Theme.text
                font.pixelSize: 14
                font.weight: Font.DemiBold
                elide: Text.ElideRight
                AppToolTip { visible: ytArea.containsMouse && ytTitle.truncated; text: ytTitle.text; delay: 500 }
                MouseArea {
                    id: ytArea
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: bar.tr.albumId ? Qt.PointingHandCursor : Qt.ArrowCursor
                    onClicked: if (bar.tr.albumId) YT.open("album", bar.tr.albumId, bar.tr.album || "")
                }
            }
            Text {
                width: parent.width
                text: Player.statusText || bar.tr.artist || ""
                color: Player.state === "error" ? Theme.red : (artArea.containsMouse && bar.tr.artistId ? Theme.text : Theme.text2)
                font.pixelSize: 12
                font.underline: artArea.containsMouse && !!bar.tr.artistId && !Player.statusText
                elide: Text.ElideRight
                MouseArea {
                    id: artArea
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: bar.tr.artistId ? Qt.PointingHandCursor : Qt.ArrowCursor
                    onClicked: if (bar.tr.artistId) YT.open("artist", bar.tr.artistId, bar.tr.artist || "")
                }
            }
        }
        IconButton {
            // трек включён из эфира — можно вернуться на станцию
            id: backBtn
            visible: bar.yt && !!Player.returnStation.url
            anchors.right: likeBtn.left
            anchors.verticalCenter: parent.verticalCenter
            icon: "radio"
            tip: qsTr("Вернуться на «%1»").arg(Player.returnStation.name || qsTr("радио"))
            onClicked: Player.returnToRadio()
        }
        IconButton {
            id: likeBtn
            visible: bar.yt && !Player.track.local
            anchors.right: parent.right
            anchors.verticalCenter: parent.verticalCenter
            icon: Player.isLiked ? "heartFill" : "heart"
            iconColor: Player.isLiked ? Theme.fill2 : (hovered ? Theme.text : Theme.text2)
            tip: Player.isLiked ? qsTr("Убрать из «Любимые треки»") : qsTr("Добавить в «Любимые треки» (Ctrl+D)")
            onClicked: Player.toggleLike()
        }
        Text {
            visible: !bar.yt && !Player.hasStation
            anchors.verticalCenter: parent.verticalCenter
            text: qsTr("Выберите станцию или трек, чтобы начать")
            color: Theme.text2
            font.pixelSize: 13
        }
    }

    // ---------- по центру: управление + перемотка ----------
    Column {
        id: ctrCol
        // по центру; на узком окне сдвигается влево, чтобы не налезать на правые кнопки
        x: Math.max(left.x + left.width + 12, Math.min((bar.width - width) / 2, rightRow.x - width - 12))
        anchors.verticalCenter: parent.verticalCenter
        spacing: 4
        width: Math.max(260, Math.min(560, bar.width - 2 * Math.max(rightRow.width + 18, bar.unit + 18) - 40))

        Row {
            id: ctr
            anchors.horizontalCenter: parent.horizontalCenter
            spacing: 12
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                icon: "shuffle"
                enabled: bar.yt
                active: bar.yt && Player.shuffle
                tip: bar.yt ? (Player.shuffle ? qsTr("Перемешивание включено") : qsTr("Перемешать очередь")) : qsTr("Перемешать — для треков YouTube")
                onClicked: Player.toggleShuffle()
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                icon: "prev"
                enabled: Player.hasPrev
                tip: bar.yt ? qsTr("Предыдущий (в начале трека) / к началу трека") : qsTr("Предыдущая станция из «Мои станции»")
                onClicked: Player.prev()
            }
            Rectangle {
                id: playBtn
                width: 40; height: 40; radius: 20
                anchors.verticalCenter: parent.verticalCenter
                color: Theme.btn
                opacity: Player.hasMedia ? 1 : 0.5
                scale: playArea.pressed ? 0.95 : playArea.containsMouse ? 1.06 : 1
                Behavior on scale { NumberAnimation { duration: 100 } }
                Icon {
                    anchors.centerIn: parent
                    anchors.horizontalCenterOffset: Player.isPlaying ? 0 : 1
                    visible: !Player.isBusy
                    name: Player.isPlaying ? "pause" : "play"
                    size: 18
                    color: Theme.btnIcon
                }
                Spinner { anchors.centerIn: parent; visible: Player.isBusy; color: Theme.btnIcon; size: 20 }
                MouseArea {
                    id: playArea
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: Player.toggle()
                }
                AppToolTip { visible: playArea.containsMouse; delay: 700
                             text: Player.isPlaying ? qsTr("Пауза (Пробел)") : qsTr("Воспроизвести (Пробел)") }
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                icon: "next"
                enabled: Player.hasNext
                tip: bar.yt ? qsTr("Следующий") : qsTr("Следующая станция из «Мои станции»")
                onClicked: Player.next()
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                visible: bar.yt
                icon: Player.repeat === "one" ? "repeatOne" : "repeat"
                active: Player.repeat !== "off"
                tip: Player.repeat === "one" ? qsTr("Повтор трека") : Player.repeat === "all" ? qsTr("Повтор очереди") : qsTr("Повтор выключен")
                onClicked: Player.cycleRepeat()
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                visible: !bar.yt
                icon: "stop"
                enabled: Player.isPlaying || Player.state === "paused"
                tip: qsTr("Остановить")
                onClicked: Player.stop()
            }
            IconButton {
                id: recBtn
                objectName: "recButton"
                anchors.verticalCenter: parent.verticalCenter
                visible: !bar.yt
                icon: "rec"
                enabled: Player.hasStation
                acceptRight: true
                active: Rec.currentActive
                showDot: false
                iconColor: Rec.currentActive ? Theme.red : (hovered ? Theme.red : Theme.text2)
                tip: Rec.currentTip + (Rec.currentActive ? "" : qsTr("\nПравый клик — выбрать режим"))
                onClicked: Rec.toggleCurrent()
                onRightClicked: bar.recMenuRequested()
                // мигание во время записи (ТЗ §3: кнопка ⏺ становится красной и мигает)
                SequentialAnimation on opacity {
                    running: Rec.currentActive
                    loops: Animation.Infinite
                    NumberAnimation { to: 0.35; duration: 700; easing.type: Easing.InOutQuad }
                    NumberAnimation { to: 1.0; duration: 700; easing.type: Easing.InOutQuad }
                    onRunningChanged: if (!running) recBtn.opacity = Qt.binding(function () { return recBtn.enabled ? 1 : 0.55 })
                }
            }
        }
        SeekBar {
            visible: bar.yt
            width: parent.width
        }
        // индикатор REC под кнопками (у радио нет полосы перемотки — место свободно)
        Item {
            width: parent.width
            height: 16
            visible: !bar.yt && Rec.currentActive
            Row {
                anchors.centerIn: parent
                spacing: 6
                Rectangle { width: 6; height: 6; radius: 3; color: Theme.red; anchors.verticalCenter: parent.verticalCenter }
                Text { text: "REC"; color: Theme.red; font.pixelSize: 11; font.bold: true; font.letterSpacing: 0.5 }
                Text {
                    text: Rec.currentText
                    color: Theme.text2
                    font.pixelSize: 11
                    font.features: { "tnum": 1 }
                }
            }
        }
    }

    // ---------- справа: текст, очередь, эквалайзер, громкость ----------
    Row {
        id: rightRow
        anchors.right: parent.right
        anchors.rightMargin: 18
        anchors.verticalCenter: parent.verticalCenter
        spacing: bar.width < 1240 ? 2 : 6
        IconButton {
            objectName: "lyricsButton"
            anchors.verticalCenter: parent.verticalCenter
            icon: "mic"
            active: bar.lyricsOpen
            tip: bar.lyricsOpen ? qsTr("Закрыть текст песни (L)") : qsTr("Текст песни (L)")
            onClicked: bar.toggleLyrics()
        }
        IconButton {
            id: queueBtn
            anchors.verticalCenter: parent.verticalCenter
            icon: "queue"
            active: bar.queueOpen
            tip: qsTr("Очередь (Q)")
            onClicked: bar.toggleQueue()
        }
        IconButton {
            id: eqBtn
            anchors.verticalCenter: parent.verticalCenter
            icon: "eq"
            active: Eq.isActive
            tip: Eq.isActive ? qsTr("Эквалайзер (E) · ") + (Eq.presetName || qsTr("свои настройки")) : qsTr("Эквалайзер (E)")
            onClicked: bar.toggleEq()
        }
        IconButton {
            objectName: "alarmButton"
            anchors.verticalCenter: parent.verticalCenter
            icon: "alarm"
            active: Timers.hasNextAlarm
            tip: Timers.nextAlarmText || qsTr("Будильник")
            onClicked: bar.openAlarms()
        }
        IconButton {
            objectName: "miniButton"
            anchors.verticalCenter: parent.verticalCenter
            icon: "mini"
            tip: qsTr("Мини-плеер (Ctrl+M)")
            onClicked: Mini.open()
        }
        IconButton {
            anchors.verticalCenter: parent.verticalCenter
            icon: "panel"
            active: Settings.rightPanel
            tip: Settings.rightPanel ? qsTr("Скрыть панель «Сейчас играет»") : qsTr("Показать панель «Сейчас играет»")
            onClicked: bar.toggleRightPanel()
        }
        Rectangle { width: 1; height: 20; color: Theme.line; anchors.verticalCenter: parent.verticalCenter }
        IconButton {
            id: devBtn
            anchors.verticalCenter: parent.verticalCenter
            icon: "speaker"
            active: Eq.device !== "auto"
            showDot: false
            tip: qsTr("Устройство вывода звука")
            onClicked: { Eq.refreshDevices(); devMenu.popup(devBtn, devBtn.width - devMenu.width, -devMenu.height - 8) }
        }
        VolumeControl {
            anchors.verticalCenter: parent.verticalCenter
            sliderWidth: bar.width < 1240 ? 72 : Math.max(90, Math.min(150, bar.unit - 250))
        }
    }

    Menu {
        id: devMenu
        padding: 6
        background: Rectangle { implicitWidth: 320; color: Theme.popup; radius: 10; border.color: Theme.line }
        MenuEntry {
            enabled: false
            text: qsTr("Куда выводить звук")
        }
        Instantiator {
            model: Eq.devices
            delegate: MenuEntry {
                required property var modelData
                implicitWidth: 320
                iconName: modelData.name === Eq.device ? "check" : "speaker"
                text: modelData.description
                font.bold: modelData.name === Eq.device
                onTriggered: Eq.setDevice(modelData.name)
            }
            onObjectAdded: (index, object) => devMenu.insertItem(index + 1, object)
            onObjectRemoved: (index, object) => devMenu.removeItem(object)
        }
    }
}
