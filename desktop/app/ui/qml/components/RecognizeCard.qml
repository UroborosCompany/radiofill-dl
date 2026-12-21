import QtQuick
import QtQuick.Controls

// «Что это за песня?» (этап 7.2): карточка над панелью плеера — ход распознавания и результат
Rectangle {
    id: card
    objectName: "recognizeCard"
    signal openLyrics()
    readonly property string st: Recognize.state
    readonly property var res: Recognize.result
    readonly property bool working: st === "listening" || st === "installing"
    visible: st !== "idle"
    width: 400
    height: body.implicitHeight + 28
    radius: 14
    color: Theme.popup
    border.color: Theme.line
    opacity: visible ? 1 : 0
    Behavior on opacity { NumberAnimation { duration: 160 } }

    // результат сам скрывается, если не наводить мышь
    Timer {
        id: autoHide
        interval: card.st === "found" ? 25000 : 12000
        running: card.visible && !card.working && !hover.hovered
        onTriggered: Recognize.dismiss()
    }
    HoverHandler { id: hover }

    Column {
        id: body
        x: 14; y: 14
        width: parent.width - 28
        spacing: 10

        // ---------- слушаем / ошибка / не узнали / компоненты ----------
        Row {
            visible: card.st !== "found"
            width: parent.width
            spacing: 12
            Item {
                width: 44; height: 44
                Rectangle { anchors.fill: parent; radius: 22; color: Theme.card }
                Spinner { anchors.centerIn: parent; visible: card.working; size: 20 }
                Icon {
                    anchors.centerIn: parent
                    visible: !card.working
                    name: card.st === "notfound" ? "identify" : "alert"
                    size: 20
                    color: Theme.text2
                }
                // «пульс» во время прослушивания
                Rectangle {
                    anchors.centerIn: parent
                    width: 44; height: 44; radius: 22
                    color: "transparent"
                    border.color: Theme.text2
                    border.width: 1.5
                    visible: card.st === "listening"
                    SequentialAnimation on scale {
                        running: card.st === "listening"; loops: Animation.Infinite
                        NumberAnimation { from: 1; to: 1.35; duration: 900; easing.type: Easing.OutCubic }
                        NumberAnimation { to: 1; duration: 0 }
                    }
                    SequentialAnimation on opacity {
                        running: card.st === "listening"; loops: Animation.Infinite
                        NumberAnimation { from: 0.8; to: 0; duration: 900 }
                        NumberAnimation { to: 0.8; duration: 0 }
                    }
                }
            }
            Column {
                width: parent.width - 44 - 12 - closeA.width - 6
                anchors.verticalCenter: parent.verticalCenter
                spacing: 2
                Text {
                    width: parent.width
                    text: card.st === "listening" ? qsTr("Что это за песня?")
                        : card.st === "notfound" ? qsTr("Песню не узнали")
                        : card.st === "error" ? qsTr("Не удалось распознать")
                        : qsTr("Нужны компоненты")
                    color: Theme.text
                    font.pixelSize: 14
                    font.weight: Font.DemiBold
                    elide: Text.ElideRight
                }
                Text {
                    width: parent.width
                    text: Recognize.text
                    color: Theme.text2
                    font.pixelSize: 12
                    wrapMode: Text.WordWrap
                    maximumLineCount: 3
                    elide: Text.ElideRight
                }
            }
            IconButton {
                id: closeA
                icon: "close"; iconSize: 14
                tip: card.working ? qsTr("Отменить") : qsTr("Закрыть")
                onClicked: card.working && card.st === "listening" ? Recognize.stop() : Recognize.dismiss()
            }
        }
        Row {
            visible: card.st === "notfound" || card.st === "error" || card.st === "missing"
            spacing: 8
            leftPadding: 56
            PillButton {
                objectName: "recognizeAgain"
                implicitHeight: 30
                icon: card.st === "missing" ? "download" : "identify"
                text: card.st === "missing" ? qsTr("Установить") : qsTr("Ещё раз")
                onClicked: card.st === "missing" ? Recognize.install() : Recognize.start()
            }
        }

        // ---------- узнали ----------
        Row {
            visible: card.st === "found"
            width: parent.width
            spacing: 12
            Cover {
                width: 76; height: 76
                radius: 8
                source: card.res.cover || ""
            }
            Column {
                width: parent.width - 76 - 12 - closeB.width - 6
                spacing: 2
                Text {
                    text: qsTr("Узнано по звуку · ") + (card.res.at || "")
                    color: Theme.text2
                    font.pixelSize: 11
                }
                Text {
                    objectName: "recognizeTitle"
                    width: parent.width
                    text: card.res.title || ""
                    color: Theme.text
                    font.pixelSize: 15
                    font.weight: Font.Bold
                    wrapMode: Text.WordWrap
                    maximumLineCount: 2
                    elide: Text.ElideRight
                }
                Text {
                    width: parent.width
                    text: card.res.artist || ""
                    color: Theme.text
                    font.pixelSize: 13
                    elide: Text.ElideRight
                }
                Text {
                    width: parent.width
                    visible: text !== ""
                    text: [card.res.album || "", card.res.year || ""].filter(function (x) { return !!x }).join(" · ")
                    color: Theme.text2
                    font.pixelSize: 12
                    elide: Text.ElideRight
                }
            }
            IconButton {
                id: closeB
                icon: "close"; iconSize: 14
                tip: qsTr("Закрыть")
                onClicked: Recognize.dismiss()
            }
        }
        Row {
            visible: card.st === "found"
            spacing: 4
            PillButton {
                implicitHeight: 30
                icon: "yt"
                text: qsTr("Включить на YouTube")
                onClicked: { Recognize.dismiss(); Heard.play(card.res.artist || "", card.res.title || "") }
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                icon: Heard.currentStarred ? "starFill" : "star"
                iconColor: Heard.currentStarred ? Theme.text : (hovered ? Theme.text : Theme.text2)
                tip: Heard.currentStarred ? qsTr("Убрать из «Услышано на радио»") : qsTr("В «Услышано на радио» (Ctrl+B)")
                enabled: Player.hasSong
                onClicked: Heard.toggleCurrent()
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                icon: "note"
                tip: qsTr("Текст песни — сразу синхронно (L)")
                onClicked: card.openLyrics()
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                icon: "copy"
                tip: qsTr("Копировать название")
                onClicked: App.copyText((card.res.artist ? card.res.artist + " — " : "") + (card.res.title || ""))
            }
            IconButton {
                anchors.verticalCenter: parent.verticalCenter
                visible: (card.res.url || "") !== ""
                icon: "external"
                tip: qsTr("Открыть на shazam.com")
                onClicked: App.openUrl(card.res.url)
            }
        }
    }
}
