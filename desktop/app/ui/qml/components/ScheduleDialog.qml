import QtQuick
import QtQuick.Controls

// Окно «Запись по расписанию»: станция, время, повтор, режим (ТЗ §5.1)
Popup {
    id: dlg
    property int schedId: 0
    property var stations: []
    property string stationKey: ""
    property string repeatMode: "once"     // once | daily | days
    property int days: 0b0011111
    property string mode: "full"
    property string error: ""
    readonly property var dayNames: [qsTr("Пн"), qsTr("Вт"), qsTr("Ср"), qsTr("Чт"), qsTr("Пт"), qsTr("Сб"), qsTr("Вс")]

    function keyOf(st) { return st ? (st.uuid || st.url || "") : "" }
    function show(id) {
        stations = Rec.stationChoices()
        error = ""
        var d = id > 0 ? Rec.schedule(id) : null
        schedId = (d && d.id) ? d.id : 0
        if (d && d.id) {
            var k = keyOf(d.station)
            var found = false
            for (var i = 0; i < stations.length; i++) if (keyOf(stations[i]) === k) found = true
            if (!found && d.station && d.station.url) stations = [d.station].concat(stations)
            stationKey = k
            startField.text = d.start
            endField.text = d.end
            repeatMode = d.once ? "once" : (d.days === 127 ? "daily" : "days")
            days = d.days || 0b0011111
            mode = d.mode || "full"
        } else {
            stationKey = stations.length ? keyOf(stations[0]) : ""
            var now = new Date()
            var h = (now.getHours() + 1) % 24
            startField.text = (h < 10 ? "0" : "") + h + ":00"
            endField.text = ((h + 2) % 24 < 10 ? "0" : "") + ((h + 2) % 24) + ":00"
            repeatMode = "once"
            days = 0b0011111
            mode = "full"
        }
        open()
    }
    function accept() {
        var st = null
        for (var i = 0; i < stations.length; i++) if (keyOf(stations[i]) === stationKey) st = stations[i]
        var mask = repeatMode === "daily" ? 127 : repeatMode === "days" ? days : 0
        if (repeatMode === "days" && mask === 0) { error = qsTr("Отметьте хотя бы один день"); return }
        var err = Rec.saveSchedule({ id: schedId, station: st, start: startField.text, end: endField.text,
                                     days: mask, once: repeatMode === "once", mode: mode })
        if (err) { error = err; return }
        close()
    }

    parent: Overlay.overlay
    anchors.centerIn: parent
    width: 460
    modal: true
    focus: true
    padding: 22
    closePolicy: Popup.CloseOnEscape
    Overlay.modal: Rectangle { color: "#66000000" }
    background: Rectangle { color: Theme.popup; radius: 14; border.color: Theme.line }

    contentItem: Column {
        spacing: 14
        Text { text: dlg.schedId ? qsTr("Изменить расписание") : qsTr("Запись по расписанию"); color: Theme.text; font.pixelSize: 17; font.weight: Font.Bold }

        Column {
            width: parent.width
            spacing: 6
            Text { text: qsTr("Станция"); color: Theme.text2; font.pixelSize: 12 }
            SelectBox {
                width: parent.width
                popupWidth: width
                placeholder: dlg.stations.length ? qsTr("Выберите станцию") : qsTr("Нет станций — добавьте в «Мои станции»")
                options: dlg.stations.map(function (s) { return { value: dlg.keyOf(s), label: s.name || s.url } })
                value: dlg.stationKey
                onPicked: (v) => dlg.stationKey = v
            }
        }

        Row {
            spacing: 14
            Column {
                spacing: 6
                Text { text: qsTr("Начало"); color: Theme.text2; font.pixelSize: 12 }
                Rectangle {
                    width: 120; height: 38; radius: 10
                    color: Theme.input
                    border.color: startField.activeFocus ? Theme.text2 : Theme.line
                    TextField {
                        id: startField
                        objectName: "schedStart"
                        anchors.fill: parent
                        anchors.leftMargin: 12
                        inputMask: "99:99"
                        font.pixelSize: 15
                        font.features: { "tnum": 1 }
                        color: Theme.text
                        background: Item {}
                        selectByMouse: true
                    }
                }
            }
            Column {
                spacing: 6
                Text { text: qsTr("Конец"); color: Theme.text2; font.pixelSize: 12 }
                Rectangle {
                    width: 120; height: 38; radius: 10
                    color: Theme.input
                    border.color: endField.activeFocus ? Theme.text2 : Theme.line
                    TextField {
                        id: endField
                        objectName: "schedEnd"
                        anchors.fill: parent
                        anchors.leftMargin: 12
                        inputMask: "99:99"
                        font.pixelSize: 15
                        font.features: { "tnum": 1 }
                        color: Theme.text
                        background: Item {}
                        selectByMouse: true
                    }
                }
            }
        }
        Text {
            topPadding: -6
            width: parent.width
            text: {
                var a = startField.text.split(":"), b = endField.text.split(":")
                var s = parseInt(a[0]) * 60 + parseInt(a[1]), e = parseInt(b[0]) * 60 + parseInt(b[1])
                if (isNaN(s) || isNaN(e) || s === e) return ""
                var len = (e - s + 1440) % 1440
                return qsTr("Длительность: ") + Math.floor(len / 60) + qsTr(" ч ") + (len % 60) + qsTr(" мин") + (e < s ? qsTr(" (через полночь)") : "")
            }
            color: Theme.text2
            font.pixelSize: 12
        }

        Column {
            width: parent.width
            spacing: 8
            Text { text: qsTr("Повтор"); color: Theme.text2; font.pixelSize: 12 }
            Segmented {
                options: [{ value: "once", label: qsTr("Разово") }, { value: "daily", label: qsTr("Ежедневно") }, { value: "days", label: qsTr("По дням") }]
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
                        width: 46; height: 30; radius: 15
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
            spacing: 8
            Text { text: qsTr("Что записывать"); color: Theme.text2; font.pixelSize: 12 }
            Segmented {
                options: [{ value: "full", label: qsTr("Весь эфир") }, { value: "songs", label: qsTr("По песням") },
                          { value: "starred", label: qsTr("Только отмеченные") }]
                value: dlg.mode
                onPicked: (v) => dlg.mode = v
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

        Row {
            anchors.right: parent.right
            spacing: 8
            PillButton { text: qsTr("Отмена"); onClicked: dlg.close() }
            PillButton { primary: true; text: dlg.schedId ? qsTr("Сохранить") : qsTr("Добавить"); onClicked: dlg.accept() }
        }
    }
}
