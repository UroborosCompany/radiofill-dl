import QtQuick
import QtQuick.Controls

// Будильники: список и редактор (этап 5.3). show(0) — список, show(-1) — новый, show(id) — изменить.
Popup {
    id: dlg
    objectName: "alarmDialog"
    property string view: "list"          // list | edit
    property int alarmId: 0
    property var choices: []
    property string sourceKey: ""
    property string repeatMode: "daily"   // once | daily | days
    property int days: 0b0011111
    property real volume: 35
    property int fadeMin: 3
    property bool wake: true
    property bool shuffle: false
    property string error: ""
    readonly property var dayNames: [qsTr("Пн"), qsTr("Вт"), qsTr("Ср"), qsTr("Чт"), qsTr("Пт"), qsTr("Сб"), qsTr("Вс")]
    readonly property var srcObj: {
        for (var i = 0; i < choices.length; i++) if (choices[i].value === sourceKey) return choices[i].src
        return null
    }
    readonly property bool srcIsYt: srcObj !== null && srcObj.kind !== "station"

    function show(id) {
        error = ""
        if (id === 0) { view = "list"; open(); return }
        edit(id)
        open()
    }
    function edit(id) {
        error = ""
        choices = Timers.sourceChoices()
        var a = id > 0 ? Timers.alarm(id) : null
        if (a && a.id) {
            alarmId = a.id
            timeField.text = a.time
            labelField.text = a.label
            repeatMode = a.once ? "once" : (a.days === 127 ? "daily" : "days")
            days = a.once ? 0b0011111 : a.days
            var k = a.sourceKey, found = false
            for (var i = 0; i < choices.length; i++) if (choices[i].value === k) found = true
            if (!found && a.source && a.source.kind)
                choices = [{ value: k, label: a.sourceName, section: qsTr("Сохранённое"), src: a.source }].concat(choices)
            sourceKey = k
            volume = a.volume
            fadeMin = a.fadeMin
            wake = a.wake
            shuffle = a.shuffle
        } else {
            alarmId = 0
            timeField.text = "07:00"
            labelField.text = ""
            repeatMode = "days"
            days = 0b0011111
            sourceKey = choices.length ? choices[0].value : ""
            volume = Math.max(20, Math.min(60, Math.round(Player.volume)))
            fadeMin = 3
            wake = true
            shuffle = false
        }
        view = "edit"
    }
    function payload() {
        return { id: alarmId, label: labelField.text, time: timeField.text, repeat: repeatMode, days: days,
                 source: srcObj, volume: volume, fadeMin: fadeMin, wake: wake, shuffle: shuffle }
    }
    function accept() {
        var err = Timers.saveAlarm(payload())
        if (err) { error = err; return }
        view = "list"
    }

    parent: Overlay.overlay
    anchors.centerIn: parent
    width: 500
    modal: true
    focus: true
    padding: 22
    closePolicy: Popup.CloseOnEscape
    Overlay.modal: Rectangle { color: "#66000000" }
    background: Rectangle { color: Theme.popup; radius: 14; border.color: Theme.line }

    contentItem: Item {
        implicitHeight: dlg.view === "list" ? listCol.implicitHeight : editCol.implicitHeight

        // ================================================================ список
        Column {
            id: listCol
            visible: dlg.view === "list"
            width: parent.width
            spacing: 14
            Item {
                width: parent.width
                height: 30
                Text { text: qsTr("Будильники"); color: Theme.text; font.pixelSize: 17; font.weight: Font.Bold
                       anchors.verticalCenter: parent.verticalCenter }
                PillButton {
                    anchors.right: parent.right
                    anchors.verticalCenter: parent.verticalCenter
                    icon: "plus"; text: qsTr("Добавить")
                    onClicked: dlg.edit(-1)
                }
            }
            Text {
                visible: Timers.alarms.length === 0
                width: parent.width
                text: qsTr("Будильников пока нет. Добавьте первый — он включит станцию, плейлист YouTube или «Любимые треки», а громкость будет нарастать постепенно.")
                color: Theme.text2
                font.pixelSize: 13
                wrapMode: Text.WordWrap
                lineHeight: 1.2
            }
            ListView {
                width: parent.width
                height: Math.min(contentHeight, 340)
                visible: Timers.alarms.length > 0
                clip: true
                spacing: 6
                model: Timers.alarms
                boundsBehavior: Flickable.StopAtBounds
                delegate: Rectangle {
                    required property var modelData
                    width: ListView.view.width
                    height: 64
                    radius: 10
                    color: ra.containsMouse ? Theme.cardHover : Theme.card
                    MouseArea { id: ra; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                                onClicked: dlg.edit(modelData.id) }
                    Text {
                        id: tt
                        anchors { left: parent.left; leftMargin: 16; verticalCenter: parent.verticalCenter }
                        text: modelData.time
                        color: modelData.enabled ? Theme.text : Theme.dim
                        font.pixelSize: 26
                        font.weight: Font.Bold
                        font.features: { "tnum": 1 }
                    }
                    Column {
                        anchors { left: tt.right; leftMargin: 14; right: delBtn.left; rightMargin: 8; verticalCenter: parent.verticalCenter }
                        spacing: 2
                        Text { width: parent.width; elide: Text.ElideRight; font.pixelSize: 13
                               color: modelData.enabled ? Theme.text : Theme.dim
                               text: (modelData.label ? modelData.label + " · " : "") + modelData.daysText }
                        Text { width: parent.width; elide: Text.ElideRight; font.pixelSize: 12; color: Theme.text2
                               text: modelData.sourceName }
                        Text { width: parent.width; elide: Text.ElideRight; font.pixelSize: 11; color: Theme.text2
                               visible: modelData.enabled && modelData.nextText !== ""
                               text: modelData.nextText }
                    }
                    IconButton {
                        id: delBtn
                        anchors { right: sw.left; rightMargin: 6; verticalCenter: parent.verticalCenter }
                        icon: "trash"; iconSize: 16
                        tip: qsTr("Удалить будильник")
                        onClicked: Timers.removeAlarm(modelData.id)
                    }
                    ToggleSwitch {
                        id: sw
                        anchors { right: parent.right; rightMargin: 14; verticalCenter: parent.verticalCenter }
                        checked: modelData.enabled
                        onToggled: (v) => Timers.setAlarmEnabled(modelData.id, v)
                    }
                }
            }
            Text {
                width: parent.width
                visible: Timers.alarms.length > 0
                text: Timers.wakeAvailable
                      ? qsTr("Чтобы будильник мог разбудить компьютер из сна, программа должна оставаться запущенной (можно в трее), а в схеме электропитания Windows — разрешены «таймеры пробуждения».")
                      : qsTr("Программа должна оставаться запущенной (можно в трее).")
                color: Theme.text2
                font.pixelSize: 12
                wrapMode: Text.WordWrap
            }
            Row {
                anchors.right: parent.right
                PillButton { text: qsTr("Закрыть"); onClicked: dlg.close() }
            }
        }

        // ================================================================ редактор
        Column {
            id: editCol
            visible: dlg.view === "edit"
            width: parent.width
            spacing: 14
            Text { text: dlg.alarmId ? qsTr("Изменить будильник") : qsTr("Новый будильник"); color: Theme.text; font.pixelSize: 17; font.weight: Font.Bold }

            Row {
                spacing: 14
                Column {
                    spacing: 6
                    Text { text: qsTr("Время"); color: Theme.text2; font.pixelSize: 12 }
                    Rectangle {
                        width: 120; height: 46; radius: 10
                        color: Theme.input
                        border.color: timeField.activeFocus ? Theme.text2 : Theme.line
                        TextField {
                            id: timeField
                            objectName: "alarmTime"
                            anchors.fill: parent
                            anchors.leftMargin: 14
                            inputMask: "99:99"
                            font.pixelSize: 22
                            font.weight: Font.Bold
                            font.features: { "tnum": 1 }
                            color: Theme.text
                            background: Item {}
                            selectByMouse: true
                            onAccepted: dlg.accept()
                        }
                    }
                }
                Column {
                    spacing: 6
                    width: editCol.width - 134
                    Text { text: qsTr("Название (необязательно)"); color: Theme.text2; font.pixelSize: 12 }
                    Rectangle {
                        width: parent.width; height: 46; radius: 10
                        color: Theme.input
                        border.color: labelField.activeFocus ? Theme.text2 : Theme.line
                        TextField {
                            id: labelField
                            anchors.fill: parent
                            anchors.leftMargin: 12
                            anchors.rightMargin: 12
                            maximumLength: 60
                            placeholderText: qsTr("Например: Подъём")
                            placeholderTextColor: Theme.dim
                            font.pixelSize: 14
                            color: Theme.text
                            background: Item {}
                            selectByMouse: true
                        }
                    }
                }
            }

            Column {
                width: parent.width
                spacing: 8
                Text { text: qsTr("Повтор"); color: Theme.text2; font.pixelSize: 12 }
                Segmented {
                    options: [{ value: "once", label: qsTr("Один раз") }, { value: "daily", label: qsTr("Каждый день") }, { value: "days", label: qsTr("По дням") }]
                    value: dlg.repeatMode
                    onPicked: (v) => dlg.repeatMode = v
                }
                Row {
                    visible: dlg.repeatMode === "days"
                    spacing: 6
                    Repeater {
                        model: 7
                        delegate: Rectangle {
                            required property int index
                            readonly property bool on: (dlg.days & (1 << index)) !== 0
                            width: 50; height: 30; radius: 15
                            color: on ? Theme.fill2 : Theme.card
                            border.color: on ? Theme.fill2 : Theme.line
                            Text {
                                anchors.centerIn: parent
                                text: dlg.dayNames[index]
                                color: parent.on ? Theme.btnIcon : Theme.text2
                                font.pixelSize: 12
                                font.weight: Font.DemiBold
                            }
                            MouseArea {
                                anchors.fill: parent
                                cursorShape: Qt.PointingHandCursor
                                onClicked: dlg.days = dlg.days ^ (1 << index)
                            }
                        }
                    }
                }
            }

            Column {
                width: parent.width
                spacing: 6
                Text { text: qsTr("Что включить"); color: Theme.text2; font.pixelSize: 12 }
                SelectBox {
                    width: parent.width
                    popupWidth: width
                    placeholder: qsTr("Выберите станцию или плейлист")
                    options: dlg.choices
                    value: dlg.sourceKey
                    onPicked: (v) => dlg.sourceKey = v
                }
                Row {
                    visible: dlg.srcIsYt
                    spacing: 10
                    ToggleSwitch { checked: dlg.shuffle; onToggled: (v) => dlg.shuffle = v; anchors.verticalCenter: parent.verticalCenter }
                    Text { text: qsTr("Перемешать треки"); color: Theme.text; font.pixelSize: 13; anchors.verticalCenter: parent.verticalCenter }
                }
            }

            Column {
                width: parent.width
                spacing: 6
                Text { text: qsTr("Громкость"); color: Theme.text2; font.pixelSize: 12 }
                HSlider {
                    width: parent.width
                    from: 1; to: 100; step: 1
                    value: dlg.volume
                    defaultValue: 35
                    valueText: Math.round(dlg.volume) + " %"
                    onMoved: (v) => dlg.volume = v
                }
            }

            Column {
                width: parent.width
                spacing: 8
                Text { text: qsTr("Нарастание громкости"); color: Theme.text2; font.pixelSize: 12 }
                Segmented {
                    options: [{ value: "0", label: qsTr("Сразу") }, { value: "1", label: qsTr("1 мин") }, { value: "3", label: qsTr("3 мин") },
                              { value: "5", label: qsTr("5 мин") }, { value: "10", label: qsTr("10 мин") }]
                    value: String(dlg.fadeMin)
                    onPicked: (v) => dlg.fadeMin = parseInt(v)
                }
            }

            Item {
                width: parent.width
                height: Math.max(wakeCol.implicitHeight, 30)
                Column {
                    id: wakeCol
                    anchors { left: parent.left; right: wakeSw.left; rightMargin: 12 }
                    spacing: 2
                    Text { text: qsTr("Разбудить компьютер из сна"); color: Theme.text; font.pixelSize: 13 }
                    Text {
                        width: parent.width
                        text: Timers.wakeAvailable
                              ? qsTr("Нужны разрешённые «таймеры пробуждения» в электропитании Windows. Из гибернации и при закрытой крышке ноутбука может не сработать.")
                              : qsTr("Доступно только в Windows.")
                        color: Theme.text2
                        font.pixelSize: 11
                        wrapMode: Text.WordWrap
                    }
                }
                ToggleSwitch {
                    id: wakeSw
                    anchors.right: parent.right
                    anchors.top: parent.top
                    checked: dlg.wake
                    onToggled: (v) => dlg.wake = v
                }
            }

            Text {
                visible: dlg.error !== ""
                width: parent.width
                text: dlg.error
                color: Theme.red
                font.pixelSize: 13
                wrapMode: Text.WordWrap
            }

            Item {
                width: parent.width
                height: 36
                Row {
                    spacing: 8
                    anchors.verticalCenter: parent.verticalCenter
                    PillButton { icon: "play"; text: qsTr("Проверить"); enabled: dlg.srcObj !== null
                                 onClicked: { dlg.close(); Timers.testAlarm(dlg.payload()) } }
                }
                Row {
                    anchors.right: parent.right
                    anchors.verticalCenter: parent.verticalCenter
                    spacing: 8
                    PillButton { text: qsTr("Назад"); onClicked: { dlg.error = ""; dlg.view = "list" } }
                    PillButton { primary: true; text: dlg.alarmId ? qsTr("Сохранить") : qsTr("Добавить"); onClicked: dlg.accept() }
                }
            }
        }
    }
}
