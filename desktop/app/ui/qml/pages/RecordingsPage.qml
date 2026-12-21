import QtQuick
import QtQuick.Controls
import "../components"

// «Записи» (ТЗ §5.1): идущие записи, список файлов, расписание
Item {
    id: page
    property string tab: "files"
    signal renameRequested(int recId, string name)
    signal scheduleRequested(int schedId)

    Column {
        id: head
        x: 26
        width: page.width - 52
        spacing: 14
        Item {
            width: parent.width
            height: title.height
            PageTitle { id: title; text: qsTr("Записи") }
            Row {
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                spacing: 8
                PillButton {
                    icon: "clock"
                    text: qsTr("Запись по расписанию")
                    onClicked: page.scheduleRequested(0)
                }
                PillButton {
                    icon: "folder"
                    text: qsTr("Открыть папку")
                    onClicked: Rec.openFolder(0)
                }
            }
        }
        Segmented {
            options: [{ value: "files", label: qsTr("Записи") },
                      { value: "schedule", label: qsTr("Расписание") + (Rec.schedulesModel.count ? " · " + Rec.schedulesModel.count : "") }]
            value: page.tab
            onPicked: (v) => page.tab = v
        }
    }

    // ================================================================ записи
    ListView {
        id: list
        visible: page.tab === "files"
        anchors { left: parent.left; right: parent.right; top: head.bottom; bottom: parent.bottom; topMargin: 12 }
        leftMargin: 26
        rightMargin: 26
        bottomMargin: 20
        clip: true
        model: Rec.recordingsModel
        boundsBehavior: Flickable.StopAtBounds
        ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

        header: Column {
            width: list.width - 52
            spacing: 8
            bottomPadding: Rec.activeModel.count ? 10 : 0
            Text {
                visible: Rec.activeModel.count > 0
                text: qsTr("Идёт запись")
                color: Theme.text
                font.pixelSize: 15
                font.weight: Font.Bold
                bottomPadding: 2
            }
            Repeater {
                model: Rec.activeModel
                delegate: Rectangle {
                    required property var model
                    width: parent.width
                    height: 74
                    radius: 12
                    color: Theme.card
                    border.color: Qt.rgba(Theme.red.r, Theme.red.g, Theme.red.b, 0.45)
                    Rectangle {
                        id: dot
                        x: 18
                        anchors.verticalCenter: parent.verticalCenter
                        width: 12; height: 12; radius: 6
                        color: model.state === "recording" ? Theme.red : Theme.text2
                        SequentialAnimation on opacity {
                            running: model.state === "recording"
                            loops: Animation.Infinite
                            NumberAnimation { to: 0.3; duration: 700 }
                            NumberAnimation { to: 1; duration: 700 }
                        }
                    }
                    Column {
                        anchors { left: dot.right; leftMargin: 16; right: acts.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
                        spacing: 3
                        Text {
                            width: parent.width
                            text: model.station
                            color: Theme.text
                            font.pixelSize: 15
                            font.weight: Font.DemiBold
                            elide: Text.ElideRight
                        }
                        Text {
                            width: parent.width
                            text: model.stateText + " · " + model.modeText.toLowerCase() + " · " + model.elapsed + " · " + model.size
                                  + (model.fmt ? " · " + model.fmt : "")
                                  + (model.mode !== "full" ? qsTr(" · песен сохранено: ") + model.saved : "")
                                  + (model.until ? qsTr(" · до ") + model.until : "")
                            color: Theme.text2
                            font.pixelSize: 12
                            font.features: { "tnum": 1 }
                            elide: Text.ElideRight
                        }
                        Text {
                            width: parent.width
                            visible: model.title !== ""
                            text: qsTr("В эфире: ") + (model.artist ? model.artist + " — " : "") + model.title
                            color: Theme.text2
                            font.pixelSize: 12
                            elide: Text.ElideRight
                        }
                    }
                    Row {
                        id: acts
                        anchors { right: parent.right; rightMargin: 12; verticalCenter: parent.verticalCenter }
                        spacing: 6
                        IconButton {
                            anchors.verticalCenter: parent.verticalCenter
                            visible: model.title !== ""
                            icon: model.starred ? "starFill" : "star"
                            iconColor: model.starred ? Theme.text : (hovered ? Theme.text : Theme.text2)
                            tip: model.mode === "starred"
                                 ? (model.starred ? qsTr("Песня отмечена — сохранится") : qsTr("Отметить — песня сохранится в записи"))
                                 : (model.starred ? qsTr("Убрать из «Услышано на радио»") : qsTr("В «Услышано на радио»"))
                            onClicked: Rec.starSession(model.id)
                        }
                        PillButton {
                            // эту станцию сейчас не слушают (играет другая, YouTube или запись) — включить эфир
                            readonly property bool live: !Player.isTrack && Player.hasStation
                                                         && (model.uuid ? Player.station.uuid === model.uuid
                                                                        : Player.station.name === model.station)
                            visible: !live
                            anchors.verticalCenter: parent.verticalCenter
                            icon: "radio"
                            text: qsTr("Слушать")
                            onClicked: Rec.listen(model.id)
                        }
                        PillButton {
                            anchors.verticalCenter: parent.verticalCenter
                            icon: "stop"
                            text: qsTr("Остановить")
                            onClicked: Rec.stop(model.id)
                        }
                    }
                }
            }
            Text {
                visible: Rec.activeModel.count > 0 && list.count > 0
                text: qsTr("Сохранённые")
                color: Theme.text
                font.pixelSize: 15
                font.weight: Font.Bold
                topPadding: 10
            }
        }

        section.property: "day"
        section.delegate: Text {
            required property string section
            text: section
            color: Theme.text
            font.pixelSize: 15
            font.weight: Font.Bold
            topPadding: 14
            bottomPadding: 6
        }
        delegate: Column {
            id: rowCol
            required property var model
            required property int index
            property bool expanded: false
            width: list.width - 52

            Rectangle {
                id: row
                readonly property bool hot: a.containsMouse || yb.hovered || fb.hovered || mb.hovered || xb.hovered
                width: parent.width
                height: 60
                radius: 8
                color: hot ? Theme.hl : "transparent"
                opacity: model.exists ? 1 : 0.5

                Item {
                    id: art
                    x: 8
                    width: 44; height: 44
                    anchors.verticalCenter: parent.verticalCenter
                    Cover {
                        anchors.fill: parent
                        source: model.thumb
                        fallbackIcon: model.kind === "full" ? "recdisk" : "note"
                        radius: 6
                    }
                    Rectangle {
                        anchors.fill: parent
                        radius: 6
                        color: "#80000000"
                        visible: row.hot && model.exists
                        Icon { anchors.centerIn: parent; name: "play"; size: 18; color: "white" }
                    }
                }
                Column {
                    anchors { left: art.right; leftMargin: 12; right: meta.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
                    spacing: 2
                    Row {
                        width: parent.width
                        spacing: 6
                        Text {
                            id: tt
                            width: Math.min(implicitWidth, parent.width - (badge.visible ? badge.width + 6 : 0))
                            text: model.title
                            color: Theme.text
                            font.pixelSize: 14
                            elide: Text.ElideRight
                        }
                        Rectangle {
                            id: badge
                            visible: model.incomplete || model.recording || !model.exists
                            anchors.verticalCenter: tt.verticalCenter
                            width: bt.implicitWidth + 10; height: 16; radius: 8
                            color: model.recording ? Theme.red : Theme.hl
                            Text {
                                id: bt
                                anchors.centerIn: parent
                                text: model.recording ? qsTr("идёт запись") : !model.exists ? qsTr("файл не найден") : qsTr("неполная")
                                font.pixelSize: 10
                                color: model.recording ? "white" : Theme.text2
                            }
                        }
                    }
                    Text {
                        width: parent.width
                        text: model.kind === "full"
                              ? (model.songCount ? model.songCount + " " + page.plural(model.songCount, qsTr("песня"), qsTr("песни"), qsTr("песен")) + qsTr(" в записи") : qsTr("без названий песен"))
                              : model.artist
                        visible: text !== ""
                        color: Theme.text2
                        font.pixelSize: 12
                        elide: Text.ElideRight
                    }
                }
                Column {
                    id: meta
                    anchors { right: btns.left; rightMargin: 10; verticalCenter: parent.verticalCenter }
                    width: Math.min(240, row.width * 0.3)
                    spacing: 2
                    Text {
                        width: parent.width
                        horizontalAlignment: Text.AlignRight
                        text: model.station + " · " + model.time
                        color: Theme.text2
                        font.pixelSize: 12
                        elide: Text.ElideLeft
                    }
                    Text {
                        width: parent.width
                        horizontalAlignment: Text.AlignRight
                        text: model.durationText + " · " + model.sizeText + (model.fmt ? " · " + model.fmt : "")
                        color: Theme.text2
                        font.pixelSize: 11
                        font.features: { "tnum": 1 }
                    }
                }
                Row {
                    id: btns
                    anchors { right: parent.right; rightMargin: 6; verticalCenter: parent.verticalCenter }
                    IconButton {
                        id: xb
                        visible: model.kind === "full" && model.songCount > 0
                        icon: rowCol.expanded ? "chevronDown" : "chevronRight"; iconSize: 15
                        tip: rowCol.expanded ? qsTr("Скрыть список песен") : qsTr("Песни в записи")
                        onClicked: rowCol.expanded = !rowCol.expanded
                    }
                    IconButton {
                        id: yb
                        visible: model.kind === "song"
                        icon: "yt"; iconSize: 15
                        opacity: row.hot ? 1 : 0
                        tip: qsTr("Найти и включить на YouTube")
                        onClicked: Rec.findOnYouTube(model.id)
                    }
                    IconButton {
                        id: fb
                        icon: "folder"; iconSize: 15
                        opacity: row.hot ? 1 : 0
                        tip: qsTr("Показать в папке")
                        onClicked: Rec.openFolder(model.id)
                    }
                    IconButton {
                        id: mb
                        icon: "more"; iconSize: 15
                        opacity: row.hot ? 1 : 0
                        tip: qsTr("Ещё")
                        onClicked: { recMenu.it = model; recMenu.popup() }
                    }
                }
                MouseArea {
                    id: a
                    anchors.fill: parent
                    z: -1
                    hoverEnabled: true
                    acceptedButtons: Qt.LeftButton | Qt.RightButton
                    onClicked: (m) => {
                        if (m.button === Qt.RightButton) { recMenu.it = model; recMenu.popup() }
                        else if (m.x < art.x + art.width + 4) Rec.play(model.id)
                    }
                    onDoubleClicked: Rec.play(model.id)
                }
            }
            // песни внутри «Весь эфир» — щелчок включает запись с этого места
            Column {
                visible: rowCol.expanded
                width: parent.width
                leftPadding: 64
                bottomPadding: 6
                Repeater {
                    model: rowCol.expanded ? rowCol.model.songs : []
                    delegate: Rectangle {
                        required property var modelData
                        width: rowCol.width - 64
                        height: 30
                        radius: 6
                        color: sa.containsMouse ? Theme.hl : "transparent"
                        Text {
                            id: st
                            x: 8
                            anchors.verticalCenter: parent.verticalCenter
                            text: page.hms(modelData.t)
                            color: Theme.text2
                            font.pixelSize: 12
                            font.features: { "tnum": 1 }
                            width: 54
                        }
                        Text {
                            anchors { left: st.right; leftMargin: 8; right: parent.right; rightMargin: 8; verticalCenter: parent.verticalCenter }
                            text: (modelData.artist ? modelData.artist + " — " : "") + modelData.title
                            color: Theme.text
                            font.pixelSize: 13
                            elide: Text.ElideRight
                        }
                        MouseArea {
                            id: sa
                            anchors.fill: parent
                            hoverEnabled: true
                            cursorShape: Qt.PointingHandCursor
                            acceptedButtons: Qt.LeftButton | Qt.RightButton
                            onClicked: (m) => {
                                if (m.button === Qt.RightButton)
                                    App.songMenu({ artist: modelData.artist, title: modelData.title,
                                                   text: (modelData.artist ? modelData.artist + " — " : "") + modelData.title,
                                                   station: rowCol.model.station, stationUuid: rowCol.model.stationUuid })
                                else Rec.playAt(rowCol.model.id, modelData.t)
                            }
                            AppToolTip { visible: sa.containsMouse; delay: 700
                                         text: qsTr("Включить запись с этого места · правый клик — меню песни") }
                        }
                    }
                }
            }
        }
    }
    EmptyState {
        anchors.centerIn: parent
        anchors.verticalCenterOffset: 40
        visible: page.tab === "files" && list.count === 0 && Rec.activeModel.count === 0
        icon: "recdisk"
        title: qsTr("Записей пока нет")
        text: qsTr("Включите станцию и нажмите кнопку записи в плеере (или Ctrl+R). Правый клик по ней — выбор режима: ")
              + qsTr("весь эфир одним файлом, по песням (каждая песня — отдельный файл с тегами и обложкой) ")
              + qsTr("или только песни, отмеченные звёздочкой. Записывать можно и станцию, которую вы сейчас не слушаете — ")
              + qsTr("через меню станции «⋯ → Записать».")
    }

    // ================================================================ расписание
    ListView {
        id: sched
        visible: page.tab === "schedule"
        anchors { left: parent.left; right: parent.right; top: head.bottom; bottom: parent.bottom; topMargin: 12 }
        leftMargin: 26
        rightMargin: 26
        clip: true
        spacing: 8
        model: Rec.schedulesModel
        boundsBehavior: Flickable.StopAtBounds
        delegate: Rectangle {
            required property var model
            width: sched.width - 52
            height: 64
            radius: 12
            color: Theme.card
            opacity: model.enabled ? 1 : 0.6
            Icon {
                id: ci
                x: 18
                anchors.verticalCenter: parent.verticalCenter
                name: "clock"; size: 20
                color: model.running ? Theme.red : Theme.text2
            }
            Column {
                anchors { left: ci.right; leftMargin: 16; right: sacts.left; rightMargin: 12; verticalCenter: parent.verticalCenter }
                spacing: 3
                Text { width: parent.width; text: model.station; color: Theme.text; font.pixelSize: 15; font.weight: Font.DemiBold; elide: Text.ElideRight }
                Text {
                    width: parent.width
                    text: model.text + " · " + model.modeText.toLowerCase() + " · "
                          + (model.running ? qsTr("идёт запись") : qsTr("следующая: ") + model.next)
                    color: Theme.text2
                    font.pixelSize: 12
                    elide: Text.ElideRight
                }
            }
            Row {
                id: sacts
                anchors { right: parent.right; rightMargin: 12; verticalCenter: parent.verticalCenter }
                spacing: 6
                ToggleSwitch {
                    anchors.verticalCenter: parent.verticalCenter
                    checked: model.enabled
                    onToggled: (v) => Rec.setScheduleEnabled(model.id, v)
                }
                IconButton { anchors.verticalCenter: parent.verticalCenter; icon: "edit"; tip: qsTr("Изменить"); onClicked: page.scheduleRequested(model.id) }
                IconButton { anchors.verticalCenter: parent.verticalCenter; icon: "trash"; tip: qsTr("Удалить"); onClicked: Rec.removeSchedule(model.id) }
            }
        }
        footer: Text {
            width: sched.width - 52
            topPadding: 14
            visible: sched.count > 0
            text: qsTr("Запись по расписанию работает, пока программа запущена (можно свернуть в трей). ")
                  + qsTr("Пока идёт запись, компьютер не уходит в сон.")
            color: Theme.text2
            font.pixelSize: 12
            wrapMode: Text.WordWrap
        }
    }
    EmptyState {
        anchors.centerIn: parent
        visible: page.tab === "schedule" && sched.count === 0
        icon: "clock"
        title: qsTr("Расписание пусто")
        text: qsTr("«Записать станцию с 20:00 до 22:00» — разово, ежедневно или по дням недели. ")
              + qsTr("Нажмите «Запись по расписанию» вверху.")
    }

    Menu {
        id: recMenu
        property var it: ({})
        padding: 6
        MenuEntry { iconName: "play"; text: qsTr("Воспроизвести"); enabled: !!recMenu.it.exists; onTriggered: Rec.play(recMenu.it.id) }
        MenuEntry {
            iconName: "yt"; text: qsTr("Найти на YouTube")
            visible: recMenu.it.kind === "song"; height: visible ? implicitHeight : 0
            onTriggered: Rec.findOnYouTube(recMenu.it.id)
        }
        MenuEntry { iconName: "edit"; text: qsTr("Переименовать…"); enabled: !!recMenu.it.exists && !recMenu.it.recording
                    onTriggered: page.renameRequested(recMenu.it.id, Rec.fileName(recMenu.it.id)) }
        MenuEntry { iconName: "folder"; text: qsTr("Показать в папке"); onTriggered: Rec.openFolder(recMenu.it.id) }
        MenuEntry { iconName: "copy"; text: qsTr("Копировать путь к файлу"); onTriggered: App.copyText(recMenu.it.path) }
        MenuSeparator { contentItem: Rectangle { implicitHeight: 1; color: Theme.line } }
        MenuEntry { iconName: "trash"; text: recMenu.it.exists ? qsTr("Удалить в корзину") : qsTr("Убрать из списка")
                    enabled: !recMenu.it.recording; onTriggered: Rec.remove(recMenu.it.id) }
        MenuEntry { iconName: "trash"; text: qsTr("Убрать из списка все пропавшие файлы")
                    visible: !recMenu.it.exists; height: visible ? implicitHeight : 0; onTriggered: Rec.clearMissing() }
    }

    function plural(n, one, few, many) {
        if (Settings.activeLanguage === "en") return n === 1 ? one : many
        var m10 = n % 10, m100 = n % 100
        if (m10 === 1 && m100 !== 11) return one
        if (m10 >= 2 && m10 <= 4 && (m100 < 12 || m100 > 14)) return few
        return many
    }
    function hms(t) {
        t = Math.floor(t)
        var h = Math.floor(t / 3600), m = Math.floor(t % 3600 / 60), s = t % 60
        return (h ? h + ":" + (m < 10 ? "0" : "") : "") + m + ":" + (s < 10 ? "0" : "") + s
    }
}
