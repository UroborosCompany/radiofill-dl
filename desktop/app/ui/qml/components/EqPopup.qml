import QtQuick
import QtQuick.Controls

// Окно эквалайзера над плеером (макет: .eq, ширина ≈580 px, справа снизу)
Popup {
    id: eqp
    objectName: "eqPopup"
    width: 600
    padding: 18
    focus: true
    closePolicy: Popup.CloseOnEscape | Popup.CloseOnPressOutside
    property real closedAt: 0
    signal openSoundSettings()

    function toggle() {
        if (visible) { close(); return }
        if (Date.now() - closedAt < 250) return   // клик по кнопке EQ, который только что закрыл окно
        open()
    }
    onClosed: { closedAt = Date.now(); if (Eq.bypass) Eq.setBypass(false) }

    background: Rectangle {
        color: Theme.popup
        radius: 14
        border.color: Theme.line
        // мягкая тень
        Rectangle {
            z: -1
            anchors.fill: parent
            anchors.margins: -1
            anchors.topMargin: 2
            anchors.bottomMargin: -10
            radius: 16
            color: Theme.shadow
            opacity: 0.35
        }
    }

    enter: Transition {
        NumberAnimation { property: "opacity"; from: 0; to: 1; duration: 140 }
        NumberAnimation { property: "y"; from: eqp.y + 8; to: eqp.y; duration: 160; easing.type: Easing.OutCubic }
    }
    exit: Transition { NumberAnimation { property: "opacity"; from: 1; to: 0; duration: 100 } }

    readonly property var presetOptions: {
        var out = []
        var p = Eq.presets
        for (var i = 0; i < p.length; i++)
            out.push({ value: p[i].id, label: p[i].name, section: p[i].builtin ? qsTr("Встроенные") : qsTr("Мои пресеты") })
        return out
    }
    readonly property bool eqOn: Eq.enabled && !Eq.bypass

    function fmtDb(v, plus) {
        var r = Math.round(v * 2) / 2
        if (r === 0) return qsTr("0 дБ")
        var s = Math.abs(r) % 1 === 0 ? Math.abs(r).toFixed(0) : Math.abs(r).toFixed(1).replace(".", ",")
        return (r > 0 ? (plus === false ? "" : "+") : "−") + s + qsTr(" дБ")
    }

    NameDialog { id: nameDlg }

    contentItem: Column {
        spacing: 12

        // ---------- шапка ----------
        Item {
            width: parent.width
            height: 34
            Row {
                anchors.verticalCenter: parent.verticalCenter
                spacing: 10
                ToggleSwitch {
                    anchors.verticalCenter: parent.verticalCenter
                    checked: Eq.enabled
                    onToggled: (v) => Eq.setEnabled(v)
                }
                Text {
                    anchors.verticalCenter: parent.verticalCenter
                    text: qsTr("Эквалайзер")
                    color: Theme.text
                    font.pixelSize: 15
                    font.weight: Font.Bold
                }
            }
            Row {
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                spacing: 6
                PillButton {
                    id: abBtn
                    anchors.verticalCenter: parent.verticalCenter
                    implicitHeight: 30
                    text: "A/B"
                    checked: Eq.bypass
                    enabled: Eq.enabled
                    onClicked: Eq.setBypass(!Eq.bypass)
                    AppToolTip { visible: abArea.containsMouse; delay: 500; below: true
                                 text: Eq.bypass ? qsTr("Сейчас без эквалайзера (B). Нажмите, чтобы вернуть (A)")
                                                 : qsTr("Сравнить с исходным звуком") }
                    MouseArea { id: abArea; anchors.fill: parent; hoverEnabled: true; acceptedButtons: Qt.NoButton }
                }
                SelectBox {
                    id: presetBox
                    anchors.verticalCenter: parent.verticalCenter
                    width: 230
                    compact: true
                    options: eqp.presetOptions
                    value: Eq.presetId
                    placeholder: qsTr("Свои настройки")
                    suffix: Eq.modified && Eq.presetId !== "" ? qsTr("  •  изменён") : ""
                    popupWidth: 260
                    maxPopupHeight: 420
                    onPicked: (v) => Eq.applyPreset(v)
                }
                IconButton {
                    id: moreBtn
                    anchors.verticalCenter: parent.verticalCenter
                    icon: "more"
                    tipBelow: true
                    tip: qsTr("Пресеты: сохранить, переименовать, экспорт…")
                    onClicked: moreMenu.popup(moreBtn, 0, moreBtn.height + 4)
                }
            }
        }

        // ---------- кривая + ползунки ----------
        Item {
            id: board
            width: parent.width
            height: 66 + 6 + 170
            readonly property real preW: 48
            readonly property real gap: 14
            readonly property real bandsX: preW + gap * 2 + 1
            readonly property real bandsW: width - bandsX

            EqCurve {
                id: curve
                x: board.bandsX
                width: board.bandsW
                height: 66
                range: 10
                points: Eq.curve
                freqs: Eq.curveFreqs
                dimmed: !eqp.eqOn
                opacity: eqp.eqOn ? 1 : 0.4
            }

            // Preamp
            EqSlider {
                x: 0
                y: 66 + 6
                width: board.preW
                height: 170
                from: -12; to: 12
                value: Eq.preamp
                label: "Preamp"
                accent: true
                enabled: eqp.eqOn
                opacity: eqp.eqOn ? 1 : 0.35
                layer.enabled: opacity < 1      // приглушать целиком: иначе сквозь ручку просвечивает полоса
                Behavior on opacity { NumberAnimation { duration: 120 } }
                onMoved: (v) => Eq.setPreamp(v)
                onNudged: (d) => Eq.setPreamp(Eq.preamp + d)
                onReset: Eq.setPreamp(0)
            }
            Rectangle {
                x: board.preW + board.gap
                y: 66 + 14
                width: 1
                height: 150
                color: Theme.line
            }
            Row {
                x: board.bandsX
                y: 66 + 6
                width: board.bandsW
                height: 170
                enabled: eqp.eqOn
                opacity: eqp.eqOn ? 1 : 0.35
                layer.enabled: opacity < 1      // приглушать целиком: иначе сквозь ручку просвечивает полоса
                Behavior on opacity { NumberAnimation { duration: 120 } }
                Repeater {
                    model: Eq.bandLabels.length
                    EqSlider {
                        required property int index
                        width: board.bandsW / Eq.bandLabels.length
                        height: 170
                        value: Eq.gains[index]
                        label: Eq.bandLabels[index]
                        onMoved: (v) => Eq.setGain(index, v)
                        onNudged: (d) => Eq.nudgeGain(index, d)
                        onReset: Eq.setGain(index, 0)
                    }
                }
            }
        }

        // ---------- авто-Preamp и состояние ----------
        Item {
            width: parent.width
            height: 26
            Row {
                anchors.verticalCenter: parent.verticalCenter
                spacing: 10
                ToggleSwitch {
                    anchors.verticalCenter: parent.verticalCenter
                    scale: 0.85
                    checked: Eq.autoPreamp
                    onToggled: (v) => Eq.setAutoPreamp(v)
                }
                Text {
                    anchors.verticalCenter: parent.verticalCenter
                    text: qsTr("Авто-Preamp — защита от перегрузки")
                    color: Theme.text
                    font.pixelSize: 12
                }
                Text {
                    anchors.verticalCenter: parent.verticalCenter
                    visible: Eq.autoPreamp && Eq.autoPreampDb < 0 && eqp.eqOn
                    text: eqp.fmtDb(Eq.autoPreampDb)
                    color: Theme.text2
                    font.pixelSize: 12
                    font.features: { "tnum": 1 }
                }
            }
            Text {
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                text: !Eq.enabled ? qsTr("Эквалайзер выключен")
                      : Eq.bypass ? qsTr("B — исходный звук")
                      : Eq.autoPresetFrom !== "" ? qsTr("Автопресет станции")
                      : ""
                color: Theme.text2
                font.pixelSize: 12
                font.italic: true
            }
        }

        Rectangle { width: parent.width; height: 1; color: Theme.line }

        // ---------- текущая станция ----------
        Item {
            width: parent.width
            height: 32
            visible: Eq.hasStation
            Text {
                id: stLbl
                anchors.verticalCenter: parent.verticalCenter
                width: parent.width - stRow.width - 12
                text: qsTr("Станция: <b>") + Eq.stationName.replace(/&/g, "&amp;").replace(/</g, "&lt;") + "</b>"
                textFormat: Text.StyledText
                color: Theme.text2
                font.pixelSize: 12
                elide: Text.ElideRight
            }
            Row {
                id: stRow
                anchors.right: parent.right
                anchors.verticalCenter: parent.verticalCenter
                spacing: 8
                SelectBox {
                    anchors.verticalCenter: parent.verticalCenter
                    width: 210
                    compact: true
                    prefix: qsTr("Пресет: ")
                    placeholder: qsTr("не привязан")
                    options: [{ value: "", label: qsTr("не привязан"), section: "" }].concat(eqp.presetOptions)
                    value: Eq.stationPreset
                    openUp: true
                    popupWidth: 260
                    onPicked: (v) => Eq.setStationPreset(v)
                }
                Rectangle {
                    anchors.verticalCenter: parent.verticalCenter
                    width: offRow.width + 12
                    height: 30
                    radius: 8
                    color: Theme.card
                    border.color: Theme.line
                    Row {
                        id: offRow
                        anchors.centerIn: parent
                        spacing: 2
                        Text {
                            anchors.verticalCenter: parent.verticalCenter
                            text: qsTr("Громкость")
                            color: Theme.text2
                            font.pixelSize: 12
                            rightPadding: 4
                        }
                        IconButton {
                            anchors.verticalCenter: parent.verticalCenter
                            iconSize: 12
                            icon: "chevronDown"
                            tip: qsTr("Тише на 0,5 дБ")
                            onClicked: Eq.setStationOffset(Eq.stationOffset - 0.5)
                        }
                        Text {
                            anchors.verticalCenter: parent.verticalCenter
                            width: 52
                            horizontalAlignment: Text.AlignHCenter
                            text: eqp.fmtDb(Eq.stationOffset)
                            color: Eq.stationOffset !== 0 ? Theme.text : Theme.text2
                            font.pixelSize: 12
                            font.weight: Font.DemiBold
                            font.features: { "tnum": 1 }
                            MouseArea {
                                anchors.fill: parent
                                onDoubleClicked: Eq.setStationOffset(0)
                                onWheel: (w) => { Eq.setStationOffset(Eq.stationOffset + (w.angleDelta.y > 0 ? 0.5 : -0.5)); w.accepted = true }
                            }
                        }
                        IconButton {
                            anchors.verticalCenter: parent.verticalCenter
                            iconSize: 12
                            icon: "chevronDown"
                            rotation: 180
                            tip: qsTr("Громче на 0,5 дБ")
                            onClicked: Eq.setStationOffset(Eq.stationOffset + 0.5)
                        }
                    }
                }
            }
        }

        Item {
            width: parent.width
            height: hint.implicitHeight
            Text {
                id: hint
                width: parent.width - soundLink.width - 12
                text: qsTr("Колесо мыши на полосе: ±0,5 дБ. Двойной клик сбрасывает в 0.")
                color: Theme.text2
                font.pixelSize: 12
                wrapMode: Text.WordWrap
            }
            Text {
                id: soundLink
                anchors.right: parent.right
                text: qsTr("Настройки звука →")
                color: linkArea.containsMouse ? Theme.text : Theme.text2
                font.pixelSize: 12
                font.underline: linkArea.containsMouse
                MouseArea {
                    id: linkArea
                    anchors.fill: parent
                    hoverEnabled: true
                    cursorShape: Qt.PointingHandCursor
                    onClicked: { eqp.close(); eqp.openSoundSettings() }
                }
            }
        }
    }

    Menu {
        id: moreMenu
        padding: 6
        background: Rectangle { implicitWidth: 270; color: Theme.popup; radius: 10; border.color: Theme.line }
        MenuEntry {
            iconName: "save"
            text: qsTr("Сохранить как новый пресет…")
            onTriggered: nameDlg.ask(qsTr("Новый пресет"), Eq.isUserPreset ? Eq.presetName + " 2" : "", qsTr("Сохранить"),
                                     function (n) { return Eq.savePresetAs(n) })
        }
        MenuEntry {
            iconName: "check"
            text: qsTr("Обновить «%1»").arg(Eq.presetName)
            visible: Eq.isUserPreset
            height: visible ? implicitHeight : 0
            enabled: Eq.modified
            onTriggered: Eq.updatePreset()
        }
        MenuEntry {
            iconName: "edit"
            text: qsTr("Переименовать…")
            visible: Eq.isUserPreset
            height: visible ? implicitHeight : 0
            onTriggered: {
                var old = Eq.presetName
                nameDlg.ask(qsTr("Переименовать пресет"), old, qsTr("Переименовать"), function (n) { return Eq.renamePreset(old, n) })
            }
        }
        MenuEntry {
            iconName: "copy"
            text: qsTr("Дублировать")
            enabled: Eq.presetId !== ""
            onTriggered: Eq.duplicatePreset(Eq.presetId)
        }
        MenuEntry {
            iconName: "trash"
            text: qsTr("Удалить пресет")
            visible: Eq.isUserPreset
            height: visible ? implicitHeight : 0
            onTriggered: Eq.deletePreset(Eq.presetName)
        }
        MenuSeparator { contentItem: Rectangle { implicitHeight: 1; color: Theme.line } }
        MenuEntry {
            iconName: "refresh"
            text: qsTr("Сбросить все полосы в 0")
            onTriggered: Eq.resetBands()
        }
        MenuSeparator { contentItem: Rectangle { implicitHeight: 1; color: Theme.line } }
        MenuEntry { iconName: "upload"; text: qsTr("Экспорт своих пресетов…"); onTriggered: Eq.exportPresets() }
        MenuEntry { iconName: "download"; text: qsTr("Импорт пресетов…"); onTriggered: Eq.importPresets() }
    }
}
