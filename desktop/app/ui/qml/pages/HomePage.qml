import QtQuick
import QtQuick.Controls
import "../components"

Flickable {
    id: page
    signal navigate(string page, var args)
    contentHeight: col.height + 40
    clip: true
    boundsBehavior: Flickable.StopAtBounds
    ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

    function greeting() {
        var h = new Date().getHours()
        if (h < 5) return qsTr("Доброй ночи")
        if (h < 12) return qsTr("Доброе утро")
        if (h < 18) return qsTr("Добрый день")
        return qsTr("Добрый вечер")
    }

    Column {
        id: col
        x: 26
        width: page.width - 52
        spacing: 28

        PageTitle { text: page.greeting(); topPadding: 4 }

        // приветствие, если «Мои станции» пусты
        Rectangle {
            visible: Library.favoritesModel.count === 0
            width: parent.width
            height: welcome.implicitHeight + 36
            radius: 12
            gradient: Gradient {
                orientation: Gradient.Horizontal
                GradientStop { position: 0; color: Theme.cardHover }
                GradientStop { position: 1; color: Theme.card }
            }
            Column {
                id: welcome
                anchors { left: parent.left; right: parent.right; verticalCenter: parent.verticalCenter; margins: 20 }
                spacing: 6
                Text { text: qsTr("Добро пожаловать в RadioFill DL"); color: Theme.text; font.pixelSize: 17; font.weight: Font.Bold }
                Text {
                    width: parent.width
                    wrapMode: Text.WordWrap
                    color: Theme.text2
                    font.pixelSize: 13
                    text: qsTr("Более 50 000 радиостанций со всего мира. Нажмите на карточку, чтобы слушать, ♥ — чтобы добавить станцию в «Мои станции». Громкость точно настраивается колесом мыши: ±1 %, с Shift ±5 %, с Ctrl ±0,5 %.")
                }
            }
        }

        Shelf {
            width: parent.width
            title: qsTr("Мои станции")
            stationModel: Library.favoritesModel
            rows: 2
            onMoreClicked: page.navigate("favorites", {})
        }
        Shelf {
            width: parent.width
            title: qsTr("Недавно слушали")
            stationModel: Library.recentModel
            onMoreClicked: page.navigate("history", { tab: "stations" })
        }
        Shelf {
            width: parent.width
            title: Settings.countryName ? qsTr("Популярное: ") + Settings.countryName : qsTr("Популярное в вашей стране")
            stationModel: Radio.homeLocalModel
            loading: Radio.homeLoading
            onMoreClicked: page.navigate("browse", { kind: "popular", country: Settings.country })
        }
        Shelf {
            width: parent.width
            title: qsTr("Сейчас в тренде")
            stationModel: Radio.homeTrendingModel
            loading: Radio.homeLoading
            onMoreClicked: page.navigate("browse", { kind: "trending" })
        }
        Shelf {
            width: parent.width
            title: qsTr("Лучшие станции мира")
            stationModel: Radio.homeTopModel
            rows: 2
            loading: Radio.homeLoading
            onMoreClicked: page.navigate("browse", { kind: "top" })
        }
        Item {
            width: parent.width
            height: 40
            visible: !Radio.homeLoading && Radio.homeTopModel.count === 0
            PillButton {
                anchors.centerIn: parent
                icon: "refresh"
                text: qsTr("Загрузить подборки ещё раз")
                onClicked: Radio.loadHome()
            }
        }
    }
}
