import QtQuick
import QtQuick.Controls
import "../components"

Item {
    id: page
    signal navigate(string page, var args)

    Column {
        id: head
        x: 26
        width: page.width - 52
        spacing: 4
        PageTitle { text: qsTr("Мои станции") }
        Text {
            text: Library.favoritesModel.count > 0
                  ? qsTr("Станций: ") + Library.favoritesModel.count + qsTr(" · правый клик по карточке — меню")
                  : ""
            color: Theme.text2
            font.pixelSize: 12
        }
    }
    StationGrid {
        anchors { left: parent.left; right: parent.right; top: head.bottom; bottom: parent.bottom; topMargin: 12 }
        stationModel: Library.favoritesModel
    }
    Column {
        anchors.centerIn: parent
        width: Math.max(240, Math.min(page.width - 40, 440))
        spacing: 16
        visible: Library.favoritesModel.count === 0
        EmptyState {
            availableWidth: page.width - 40
            icon: "heart"
            title: qsTr("Здесь будут ваши станции")
            text: qsTr("Нажмите ♥ в плеере или выберите «Добавить в Мои станции» в меню карточки (правый клик).")
        }
        PillButton {
            anchors.horizontalCenter: parent.horizontalCenter
            primary: true
            text: qsTr("Найти станции")
            onClicked: page.navigate("browse", {})
        }
    }
}
