import QtQuick
import QtQuick.Controls

// Маленькое модальное окно «введите название». submit(name) должна вернуть "" или текст ошибки.
Popup {
    id: dlg
    property string title: qsTr("Название")
    property string okText: qsTr("Сохранить")
    property var submit: null
    property string error: ""

    function ask(titleText, initial, okLabel, fn) {
        title = titleText
        okText = okLabel || qsTr("Сохранить")
        submit = fn
        error = ""
        field.text = initial || ""
        open()
        field.selectAll()
        field.forceActiveFocus()
    }
    function accept() {
        var err = submit ? submit(field.text.trim()) : ""
        if (err) { error = err; field.forceActiveFocus(); return }
        close()
    }

    parent: Overlay.overlay
    anchors.centerIn: parent
    width: 380
    modal: true
    focus: true
    padding: 20
    closePolicy: Popup.CloseOnEscape
    Overlay.modal: Rectangle { color: "#66000000" }
    background: Rectangle { color: Theme.popup; radius: 14; border.color: Theme.line }

    contentItem: Column {
        spacing: 12
        Text { text: dlg.title; color: Theme.text; font.pixelSize: 16; font.weight: Font.Bold }
        TextField {
            id: field
            width: parent.width
            color: Theme.text
            placeholderText: qsTr("Например: Мой бас")
            placeholderTextColor: Theme.text2
            font.pixelSize: 14
            selectByMouse: true
            maximumLength: 60
            background: Rectangle { radius: 8; color: Theme.input; border.color: field.activeFocus ? Theme.text2 : Theme.line }
            onAccepted: dlg.accept()
            onTextEdited: dlg.error = ""
        }
        Text {
            visible: dlg.error !== ""
            text: dlg.error
            color: Theme.red
            font.pixelSize: 12
        }
        Row {
            anchors.right: parent.right
            spacing: 8
            PillButton { text: qsTr("Отмена"); onClicked: dlg.close() }
            PillButton { text: dlg.okText; primary: true; onClicked: dlg.accept() }
        }
    }
}
