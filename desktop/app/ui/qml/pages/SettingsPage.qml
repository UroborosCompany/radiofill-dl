import QtQuick
import QtQuick.Controls
import "../components"

Flickable {
    id: page
    objectName: "settingsPage"
    contentHeight: col.height + 40
    clip: true
    boundsBehavior: Flickable.StopAtBounds
    ScrollBar.vertical: ScrollBar { policy: ScrollBar.AsNeeded }

    function showYouTube() {
        Qt.callLater(function () { page.contentY = Math.max(0, Math.min(ytSection.y - 8, page.contentHeight - page.height)) })
    }
    function showSound() {
        Qt.callLater(function () { page.contentY = Math.max(0, Math.min(soundSection.y - 8, page.contentHeight - page.height)) })
    }
    function showRecording() {
        Qt.callLater(function () { page.contentY = Math.max(0, Math.min(recSection.y - 8, page.contentHeight - page.height)) })
    }
    signal openAlarms()
    function pct(v) { return Math.round(v * 100) + " %" }
    readonly property var presetOptions: {
        var out = [{ value: "", label: qsTr("Не задан — как настроено"), section: "" }]
        var p = Eq.presets
        for (var i = 0; i < p.length; i++)
            out.push({ value: p[i].id, label: p[i].name, section: p[i].builtin ? qsTr("Встроенные") : qsTr("Мои пресеты") })
        return out
    }

    // «− 60 с +» для числовых настроек
    component Stepper: Row {
        id: stp
        property real value: 0
        property real step: 1
        property real from: 0
        property real to: 100
        property int decimals: 0
        property string suffix: ""
        property string zeroText: ""
        signal moved(real v)
        spacing: 6
        function fmt(v) {
            if (v === 0 && zeroText) return zeroText
            var t = decimals ? v.toFixed(decimals).replace(".", ",") : String(Math.round(v))
            return (v > 0 && from < 0 ? "+" : "") + t + suffix
        }
        SmallButton { text: "−"; enabled: stp.value > stp.from; onClicked: stp.moved(Math.max(stp.from, +(stp.value - stp.step).toFixed(2))) }
        Text {
            anchors.verticalCenter: parent.verticalCenter
            width: 64
            horizontalAlignment: Text.AlignHCenter
            text: stp.fmt(stp.value)
            color: Theme.text
            font.pixelSize: 13
            font.features: { "tnum": 1 }
        }
        SmallButton { text: "+"; enabled: stp.value < stp.to; onClicked: stp.moved(Math.min(stp.to, +(stp.value + stp.step).toFixed(2))) }
    }

    component Section: Text {
        color: Theme.text
        font.pixelSize: 16
        font.weight: Font.Bold
        topPadding: 16
    }

    Column {
        id: col
        x: 26
        width: Math.min(page.width - 52, 760)
        spacing: 8

        PageTitle { text: qsTr("Настройки") }

        Section { text: qsTr("Оформление") }
        SettingRow {
            id: langRow
            width: parent.width
            // заголовок и подсказка — на обоих языках: их должен понять тот, кто не читает текущий
            readonly property string chosen: Settings.language === "system" ? Settings.systemLanguage : Settings.language
            readonly property bool pending: chosen !== Settings.activeLanguage
            title: "Язык / Language"
            hint: pending ? "Язык сменится после перезапуска · Restart the app to switch the language"
                          : qsTr("«Как в системе» — русский для русской, украинской, белорусской, казахской… Windows, иначе английский")
            Row {
                spacing: 10
                PillButton {
                    primary: true
                    visible: langRow.pending
                    anchors.verticalCenter: parent.verticalCenter
                    text: langRow.chosen === "en" ? "Restart" : "Перезапустить"
                    onClicked: App.restart()
                }
                Segmented {
                    anchors.verticalCenter: parent.verticalCenter
                    options: [{ value: "system", label: qsTr("Как в системе") }, { value: "ru", label: "Русский" }, { value: "en", label: "English" }]
                    value: Settings.language
                    onPicked: (v) => Settings.language = v
                }
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Тема")
            hint: qsTr("«Графит» — серый градиент, «Платина» — светлая")
            Segmented {
                options: [{ value: "dark", label: qsTr("Графит") }, { value: "light", label: qsTr("Платина") }, { value: "system", label: qsTr("Как в Windows") }]
                value: Settings.theme
                onPicked: (v) => Settings.theme = v
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Панель «Сейчас играет» справа")
            ToggleSwitch { checked: Settings.rightPanel; onToggled: (v) => Settings.rightPanel = v }
        }

        Section { id: soundSection; text: qsTr("Звук") }
        SettingRow {
            width: parent.width
            title: qsTr("Кривая громкости")
            hint: qsTr("«Естественная» — как слышит ухо (рекомендуется). «Линейная» — проценты как в микшере Windows.")
            Segmented {
                options: [{ value: "natural", label: qsTr("Естественная") }, { value: "linear", label: qsTr("Линейная") }]
                value: Settings.volumeCurve
                onPicked: (v) => Settings.volumeCurve = v
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Разрешить усиление до 150 %")
            hint: qsTr("Для тихих станций. Возможны искажения.")
            ToggleSwitch { checked: Settings.allowBoost; onToggled: (v) => Settings.allowBoost = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Плавное появление и затухание звука")
            hint: qsTr("При запуске, паузе и смене станции")
            ToggleSwitch { checked: Settings.fadeEnabled; onToggled: (v) => Settings.fadeEnabled = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Выравнивание громкости")
            hint: Eq.normalizer === "loudnorm"
                  ? qsTr("EBU R128 (−16 LUFS): точнее, но звук стартует примерно на 3 с позже.")
                  : Eq.normalizer === "dynaudnorm"
                    ? qsTr("Мягкое (dynaudnorm): тихие станции подтягиваются, громкие — приглушаются. Старт ≈ на 1 с позже.")
                    : qsTr("Станции звучат с разной громкостью — фильтр выравнивает их. Применяется со следующей станции или сразу (короткая пауза).")
            Segmented {
                options: [{ value: "off", label: qsTr("Выкл") }, { value: "dynaudnorm", label: qsTr("Мягкое") }, { value: "loudnorm", label: "EBU R128" }]
                value: Eq.normalizer
                onPicked: (v) => Eq.setNormalizer(v)
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Баланс")
            hint: qsTr("Двойной клик — по центру. Колесо мыши — шаг 5 %.")
            HSlider {
                width: 280
                from: -1; to: 1; step: 0.05
                centered: true
                value: Eq.balance
                valueText: Eq.balance === 0 ? qsTr("Центр") : (Eq.balance < 0 ? qsTr("Л ") : qsTr("П ")) + Math.round(Math.abs(Eq.balance) * 100) + " %"
                onMoved: (v) => Eq.setBalance(v)
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Моно")
            hint: qsTr("Оба канала смешиваются в один — удобно с одним наушником")
            ToggleSwitch { checked: Eq.mono; onToggled: (v) => Eq.setMono(v) }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Расширение стереобазы")
            hint: qsTr("Делает звук «шире» (как extrastereo). Не действует в режиме моно.")
            enabled: !Eq.mono
            opacity: enabled ? 1 : 0.5
            HSlider {
                width: 280
                from: 0; to: 1; step: 0.05
                value: Eq.width
                valueText: Eq.width === 0 ? qsTr("Выкл") : page.pct(Eq.width)
                onMoved: (v) => Eq.setWidth(v)
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Устройство вывода")
            hint: qsTr("Динамики, наушники, USB или Bluetooth. Также доступно кнопкой рядом с громкостью.")
            SelectBox {
                width: 300
                options: Eq.devices.map(function (d) { return { value: d.name, label: d.description, section: "" } })
                value: Eq.device
                placeholder: qsTr("Системное по умолчанию")
                popupWidth: 360
                onAboutToOpen: Eq.refreshDevices()
                onPicked: (v) => Eq.setDevice(v)
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Отдельная громкость для радио и YouTube")
            hint: qsTr("Появится вместе с YouTube (этап 3)")
            enabled: false
            opacity: 0.5
            ToggleSwitch { checked: false }
        }

        Section { text: qsTr("Эквалайзер") }
        SettingRow {
            width: parent.width
            title: qsTr("Пресет для радио по умолчанию")
            hint: qsTr("Включается автоматически на станциях без своего пресета. Пресет для отдельной станции выбирается в окне эквалайзера.")
            SelectBox {
                width: 300
                options: page.presetOptions
                value: Eq.radioPreset
                placeholder: qsTr("Не задан — как настроено")
                popupWidth: 300
                onPicked: (v) => Eq.setRadioPreset(v)
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Авто-Preamp (защита от перегрузки)")
            hint: qsTr("При подъёме полос общий уровень автоматически опускается, чтобы не было хрипа")
            ToggleSwitch { checked: Eq.autoPreamp; onToggled: (v) => Eq.setAutoPreamp(v) }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Свои пресеты")
            hint: qsTr("Файл JSON — можно отправить друзьям. Встроенные пресеты не экспортируются.")
            Row {
                spacing: 8
                PillButton { icon: "upload"; text: qsTr("Экспорт…"); onClicked: Eq.exportPresets() }
                PillButton { icon: "download"; text: qsTr("Импорт…"); onClicked: Eq.importPresets() }
            }
        }

        Section { text: qsTr("Радио") }
        SettingRow {
            width: parent.width
            title: qsTr("Страна для подборки «Популярное»")
            FilterSelect {
                label: qsTr("Страна")
                allText: qsTr("Не выбрана")
                options: Radio.countries
                value: Settings.country
                onPicked: (v) => {
                    Settings.country = v
                    for (var i = 0; i < Radio.countries.length; i++)
                        if (Radio.countries[i].value === v) Settings.countryName = Radio.countries[i].label
                    if (!v) Settings.countryName = ""
                }
                Component.onCompleted: Radio.loadFilters()
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("При запуске включать последнюю станцию")
            ToggleSwitch { checked: Settings.startLastStation; onToggled: (v) => Settings.startLastStation = v }
        }

        Section { id: ytSection; text: "YouTube Music" }
        // ---------- аккаунт (этап 7.3) ----------
        Rectangle {
            id: accountCard
            objectName: "accountCard"
            width: parent.width
            radius: 10
            color: Theme.card
            implicitHeight: accCol.implicitHeight + 28
            property bool manual: false
            Column {
                id: accCol
                x: 16; y: 14
                width: parent.width - 32
                spacing: 12
                Row {
                    width: parent.width
                    spacing: 14
                    Cover {
                        width: 48; height: 48
                        round: true
                        fallbackIcon: "user"
                        source: Account.signedIn ? Account.photo : ""
                        anchors.verticalCenter: parent.verticalCenter
                    }
                    Column {
                        width: parent.width - 62 - accBtns.width - 14
                        anchors.verticalCenter: parent.verticalCenter
                        spacing: 3
                        Text {
                            width: parent.width
                            text: Account.signedIn ? (Account.name || qsTr("Аккаунт YouTube Music")) : qsTr("Аккаунт YouTube Music")
                            color: Theme.text; font.pixelSize: 14; font.weight: Font.DemiBold
                            elide: Text.ElideRight
                        }
                        Text {
                            width: parent.width
                            wrapMode: Text.WordWrap
                            color: Theme.text2; font.pixelSize: 12
                            text: Account.busy ? (Account.status || qsTr("Подождите…"))
                                  : Account.signedIn ? ([Account.handle, Account.storage ? qsTr("данные входа: ") + Account.storage : ""]
                                                        .filter(function (x) { return !!x }).join(" · "))
                                  : (Account.status || qsTr("Войдите, чтобы видеть свою медиатеку, личные рекомендации, ставить лайки ")
                                                       + qsTr("и добавлять треки в свои плейлисты. Без входа всё остальное работает как раньше."))
                        }
                    }
                    Row {
                        id: accBtns
                        spacing: 8
                        anchors.verticalCenter: parent.verticalCenter
                        Spinner { anchors.verticalCenter: parent.verticalCenter; visible: Account.busy }
                        PillButton {
                            visible: Account.busy
                            text: qsTr("Отмена")
                            onClicked: Account.cancelSignIn()
                        }
                        PillButton {
                            objectName: "accSignIn"
                            visible: !Account.signedIn && !Account.busy
                            primary: true
                            icon: "user"
                            text: qsTr("Войти")
                            onClicked: Account.signIn()
                        }
                        PillButton {
                            objectName: "accSignOut"
                            visible: Account.signedIn && !Account.busy
                            text: qsTr("Выйти")
                            onClicked: Account.signOut()
                        }
                    }
                }
                Text {
                    width: parent.width
                    visible: Account.error !== ""
                    text: Account.error
                    color: Theme.red; font.pixelSize: 12
                    wrapMode: Text.WordWrap
                }
                Text {
                    visible: !Account.signedIn && !Account.busy
                    text: accountCard.manual ? qsTr("Скрыть вход вручную") : qsTr("Не получается войти? Войти вручную")
                    color: Theme.text2; font.pixelSize: 12; font.underline: manualMa.containsMouse
                    MouseArea { id: manualMa; anchors.fill: parent; hoverEnabled: true; cursorShape: Qt.PointingHandCursor
                                onClicked: accountCard.manual = !accountCard.manual }
                }
                Column {
                    width: parent.width
                    spacing: 8
                    visible: accountCard.manual && !Account.signedIn && !Account.busy
                    Text {
                        width: parent.width
                        wrapMode: Text.WordWrap
                        color: Theme.text2; font.pixelSize: 12
                        textFormat: Text.StyledText
                        text: qsTr("1. Откройте <b>music.youtube.com</b> в своём браузере и войдите в аккаунт.<br>")
                            + qsTr("2. Нажмите <b>F12</b> → вкладка «Сеть» (Network), в фильтре наберите <b>browse</b> и откройте любой раздел сайта.<br>")
                            + qsTr("3. Щёлкните запрос правой кнопкой → «Копировать» → «Копировать как cURL» (или скопируйте «Заголовки запроса»).<br>")
                            + qsTr("4. Вставьте сюда и нажмите «Войти». Это те же данные, что сохраняет обычный вход.")
                    }
                    Rectangle {
                        width: parent.width
                        height: 90
                        radius: 8
                        color: Theme.input
                        border.color: pasteArea.activeFocus ? Theme.text2 : Theme.line
                        ScrollView {
                            anchors { fill: parent; margins: 8 }
                            TextArea {
                                id: pasteArea
                                objectName: "accPaste"
                                placeholderText: "curl 'https://music.youtube.com/youtubei/v1/browse?…' -H 'cookie: …'"
                                placeholderTextColor: Theme.text2
                                color: Theme.text
                                font.pixelSize: 12
                                wrapMode: TextArea.WrapAnywhere
                                selectByMouse: true
                                background: Item {}
                            }
                        }
                    }
                    PillButton {
                        primary: true
                        text: qsTr("Войти")
                        enabled: pasteArea.text.length > 20
                        opacity: enabled ? 1 : 0.6
                        onClicked: if (Account.signInWithText(pasteArea.text)) { pasteArea.text = ""; accountCard.manual = false }
                    }
                }
            }
        }
        SettingRow {
            width: parent.width
            visible: Account.signedIn
            title: qsTr("Лайки — и на YouTube Music")
            hint: qsTr("Трек, добавленный в «Любимые треки», отмечается «Нравится» и в вашем аккаунте YouTube Music")
            ToggleSwitch { checked: Settings.ytSyncLikes; onToggled: (v) => Settings.ytSyncLikes = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Качество звука")
            hint: Settings.audioQuality === "saver" ? qsTr("Экономия трафика: около 50–70 кбит/с (Opus) — подходит для мобильного интернета.")
                                                     : qsTr("Лучшее доступное: обычно Opus около 130–160 кбит/с.")
            Segmented {
                options: [{ value: "best", label: qsTr("Лучшее") }, { value: "saver", label: qsTr("Экономия трафика") }]
                value: Settings.audioQuality
                onPicked: (v) => Settings.audioQuality = v
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Бесконечный микс")
            hint: qsTr("Когда очередь заканчивается, добавлять похожие треки")
            ToggleSwitch { checked: Settings.endlessMix; onToggled: (v) => Settings.endlessMix = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Возвращаться на радио после трека")
            hint: qsTr("Песня из эфира, включённая на YouTube, доиграла — снова включить ту станцию")
            ToggleSwitch { checked: Settings.returnToRadio; onToggled: (v) => Settings.returnToRadio = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Запоминать позицию в длинных треках")
            hint: qsTr("Для треков длиннее 10 минут (миксы, подкасты) — продолжить с того же места")
            ToggleSwitch { checked: Settings.rememberPositions; onToggled: (v) => Settings.rememberPositions = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Обновлять компоненты автоматически")
            hint: qsTr("YouTube часто меняется. Раз в сутки программа проверяет новую версию yt-dlp и тихо скачивает её.")
            ToggleSwitch { checked: Settings.autoUpdateDeps; onToggled: (v) => Settings.autoUpdateDeps = v }
        }
        SettingRow {
            id: depsRow
            width: parent.width
            title: qsTr("Компоненты YouTube")
            readonly property var v: YT.depsInfo
            hint: {
                var p = []
                p.push("yt-dlp " + (v.ytdlp || "—") + (v.ytdlpPending ? qsTr(" (после перезапуска: ") + v.ytdlpPending + ")" : ""))
                p.push("yt-dlp-ejs " + (v.ejs || "—"))
                p.push("Deno " + (v.deno || qsTr("не найден")))
                p.push("ytmusicapi " + (v.ytmusicapi || "—"))
                var s = p.join(" · ")
                if (YT.updateStatus) s += "\n" + YT.updateStatus
                return s
            }
            Row {
                spacing: 8
                Spinner { anchors.verticalCenter: parent.verticalCenter; visible: YT.updating }
                PillButton {
                    icon: "refresh"
                    text: YT.updating ? qsTr("Обновляю…") : qsTr("Обновить компоненты")
                    enabled: !YT.updating
                    opacity: enabled ? 1 : 0.6
                    onClicked: YT.updateComponents()
                }
            }
            Component.onCompleted: YT.refreshDeps()
        }

        Section { id: recSection; text: qsTr("Запись эфира") }
        SettingRow {
            width: parent.width
            title: qsTr("Папка для записей")
            hint: Rec.baseDir + qsTr("\nВнутри — папки по станциям и датам: <Станция>\\<Дата>\\")
            Row {
                spacing: 8
                PillButton { icon: "folder"; text: qsTr("Изменить…"); onClicked: Rec.pickFolder() }
                PillButton { visible: Settings.recordDir !== ""; text: qsTr("По умолчанию"); onClicked: Rec.resetFolder() }
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Режим по умолчанию")
            hint: qsTr("Для кнопки записи и Ctrl+R. Правый клик по кнопке — другой режим на один раз")
            Segmented {
                options: [{ value: "full", label: qsTr("Весь эфир") }, { value: "songs", label: qsTr("По песням") }, { value: "starred", label: qsTr("Только отмеченные") }]
                value: Settings.recordMode
                onPicked: (v) => Settings.recordMode = v
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Имя файла песни")
            hint: qsTr("{artist} — исполнитель, {title} — название, {station}, {date}, {time}")
            Rectangle {
                width: 240; height: 34; radius: 8
                color: Theme.input
                border.color: songTpl.activeFocus ? Theme.text2 : Theme.line
                TextField {
                    id: songTpl
                    anchors { fill: parent; leftMargin: 10; rightMargin: 10 }
                    text: Settings.recordSongTemplate
                    color: Theme.text
                    font.pixelSize: 13
                    background: Item {}
                    selectByMouse: true
                    onEditingFinished: Settings.recordSongTemplate = text.trim() || "{artist} - {title}"
                }
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Имя файла «Весь эфир»")
            hint: "{station}, {date}, {time}"
            Rectangle {
                width: 240; height: 34; radius: 8
                color: Theme.input
                border.color: fullTpl.activeFocus ? Theme.text2 : Theme.line
                TextField {
                    id: fullTpl
                    anchors { fill: parent; leftMargin: 10; rightMargin: 10 }
                    text: Settings.recordFullTemplate
                    color: Theme.text
                    font.pixelSize: 13
                    background: Item {}
                    selectByMouse: true
                    onEditingFinished: Settings.recordFullTemplate = text.trim() || "{station} {date} {time}"
                }
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Не сохранять короче")
            hint: qsTr("«По песням»: реклама, джинглы и новости обычно короче минуты")
            Stepper { value: Settings.recordMinSong; step: 15; from: 0; to: 300; suffix: qsTr(" с"); zeroText: qsTr("всё")
                      onMoved: (v) => Settings.recordMinSong = Math.round(v) }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Сдвиг точки разреза")
            hint: qsTr("Если у песен обрезано начало — сдвиньте в минус (резать раньше), если в начале хвост прошлой песни — в плюс")
            Stepper { value: Settings.recordOffset; step: 0.5; from: -10; to: 10; decimals: 1; suffix: qsTr(" с"); zeroText: qsTr("0 с")
                      onMoved: (v) => Settings.recordOffset = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Неполные песни")
            hint: qsTr("Первая и последняя песня сеанса записаны не целиком (и песни с обрывом связи)")
            Segmented {
                options: [{ value: "mark", label: qsTr("Помечать") }, { value: "delete", label: qsTr("Удалять") }, { value: "keep", label: qsTr("Сохранять") }]
                value: Settings.recordIncomplete
                onPicked: (v) => Settings.recordIncomplete = v
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Если песня уже записана")
            hint: qsTr("«Пропускать» всё равно заменит неполную копию полной")
            Segmented {
                options: [{ value: "skip", label: qsTr("Пропускать") }, { value: "number", label: qsTr("Сохранять с номером") }]
                value: Settings.recordDuplicates
                onPicked: (v) => Settings.recordDuplicates = v
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Формат")
            hint: Settings.recordFormat === "original"
                  ? qsTr("Как вещает станция (MP3 / AAC / OGG) — без потери качества и нагрузки на компьютер")
                  : (Rec.ffmpegVersion ? qsTr("Конвертация через FFmpeg ") + Rec.ffmpegVersion + qsTr(" после сохранения файла")
                                       : qsTr("Нужен FFmpeg (≈30 МБ) — скачайте ниже. Пока его нет, записи сохраняются как есть"))
            Segmented {
                options: [{ value: "original", label: qsTr("Оригинал") }, { value: "mp3", label: "MP3 320" }, { value: "flac", label: "FLAC" }, { value: "opus", label: "Opus" }]
                value: Settings.recordFormat
                onPicked: (v) => { Settings.recordFormat = v; if (v !== "original" && !Rec.ffmpegVersion && !Rec.ffmpegBusy) Rec.downloadFfmpeg() }
            }
        }
        SettingRow {
            width: parent.width
            visible: Settings.recordFormat !== "original" || Rec.ffmpegVersion !== ""
            title: "FFmpeg"
            hint: Rec.ffmpegBusy || (Rec.ffmpegVersion ? qsTr("Установлен: ") + Rec.ffmpegVersion : qsTr("Не установлен"))
            Row {
                spacing: 8
                Spinner { anchors.verticalCenter: parent.verticalCenter; visible: Rec.ffmpegBusy !== "" }
                PillButton {
                    icon: "download"
                    text: Rec.ffmpegVersion ? qsTr("Скачать заново") : qsTr("Скачать FFmpeg")
                    enabled: Rec.ffmpegBusy === ""
                    onClicked: Rec.downloadFfmpeg()
                }
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Автостоп по времени")
            hint: qsTr("Каждая запись остановится сама через заданное время")
            Stepper { value: Settings.recordMaxMinutes; step: 30; from: 0; to: 1440; suffix: qsTr(" мин"); zeroText: qsTr("нет")
                      onMoved: (v) => Settings.recordMaxMinutes = Math.round(v) }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Автостоп по размеру")
            hint: qsTr("Запись остановится, когда наберёт столько мегабайт")
            Stepper { value: Settings.recordMaxMb; step: 100; from: 0; to: 10000; suffix: qsTr(" МБ"); zeroText: qsTr("нет")
                      onMoved: (v) => Settings.recordMaxMb = Math.round(v) }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Одновременных записей")
            hint: qsTr("Можно записывать несколько станций сразу и слушать любую другую")
            Stepper { value: Settings.recordMaxSessions; step: 1; from: 1; to: 10
                      onMoved: (v) => Settings.recordMaxSessions = Math.round(v) }
        }

        Section { text: qsTr("Текст песни") }
        SettingRow {
            width: parent.width
            title: qsTr("Подсветка")
            hint: Settings.lyricsMode === "lines" ? qsTr("Строка подсвечивается целиком.")
                  : Settings.lyricsMode === "vocals"
                    ? qsTr("Программа слушает сам трек и ставит слова туда, где их реально поют (YouTube и записи; анализ в фоне ")
                      + qsTr("несколько секунд, потом мгновенно из кэша). Для радио — «По словам».")
                  : qsTr("Слова заливаются по мере пения. Если в базе нет разметки слов, время оценивается по слогам.")
            Segmented {
                options: [{ value: "lines", label: qsTr("Построчно") }, { value: "words", label: qsTr("По словам") },
                          { value: "vocals", label: qsTr("За голосом") }]
                value: Settings.lyricsMode === "lines" || Settings.lyricsMode === "vocals" ? Settings.lyricsMode : "words"
                onPicked: (v) => Settings.lyricsMode = v
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Размер шрифта")
            hint: qsTr("Также кнопками A− / A+ в окне текста")
            Row {
                spacing: 6
                SmallButton { text: "A−"; onClicked: Settings.lyricsFontSize = Math.max(18, Settings.lyricsFontSize - 2) }
                Text { anchors.verticalCenter: parent.verticalCenter; width: 44; horizontalAlignment: Text.AlignHCenter
                       text: Settings.lyricsFontSize + " px"; color: Theme.text; font.pixelSize: 13 }
                SmallButton { text: "A+"; onClicked: Settings.lyricsFontSize = Math.min(48, Settings.lyricsFontSize + 2) }
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Фон — размытая обложка")
            ToggleSwitch { checked: Settings.lyricsBlurCover; onToggled: (v) => Settings.lyricsBlurCover = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Радио: задержка звука по умолчанию")
            hint: qsTr("На сколько секунд песня в эфире начинается позже смены названия. Для каждой станции поправка ")
                  + qsTr("подстраивается сама, когда вы нажимаете на строку, которую поют сейчас.")
            Row {
                spacing: 6
                SmallButton { text: "−0,5"; onClicked: Settings.radioDelay = Math.max(-30, Math.round((Settings.radioDelay - 0.5) * 10) / 10) }
                Text { anchors.verticalCenter: parent.verticalCenter; width: 52; horizontalAlignment: Text.AlignHCenter
                       text: Settings.radioDelay.toFixed(1).replace(".", ",") + qsTr(" с"); color: Theme.text; font.pixelSize: 13 }
                SmallButton { text: "+0,5"; onClicked: Settings.radioDelay = Math.min(60, Math.round((Settings.radioDelay + 0.5) * 10) / 10) }
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Сохранённые тексты")
            hint: qsTr("Найденные тексты хранятся на компьютере, чтобы открываться мгновенно. Сдвиги треков при очистке сохраняются.\n")
                  + qsTr("Источники: LRCLIB (lrclib.net), YouTube Music, ваши файлы .lrc.")
            PillButton { icon: "trash"; text: qsTr("Очистить"); onClicked: Lyrics.clearCache() }
        }

        Section { text: qsTr("Будильник") }
        SettingRow {
            width: parent.width
            title: qsTr("Будильники")
            hint: Timers.nextAlarmText || (Timers.alarms.length ? qsTr("Все будильники выключены") : qsTr("Пока нет ни одного"))
            PillButton { icon: "alarm"; text: qsTr("Настроить…"); onClicked: page.openAlarms() }
        }

        Section { text: "Windows" }
        SettingRow {
            width: parent.width
            title: qsTr("Закрытие окна сворачивает в трей")
            hint: App.trayAvailable ? qsTr("Музыка продолжит играть. Выход — через меню значка в трее.") : qsTr("Трей недоступен в этой системе")
            enabled: App.trayAvailable
            ToggleSwitch { checked: Settings.closeToTray; onToggled: (v) => Settings.closeToTray = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Медиаклавиши и системная панель")
            hint: Media.statusText
        }
        SettingRow {
            width: parent.width
            title: qsTr("Мини-плеер при сворачивании и закрытии окна")
            hint: qsTr("Только когда играет музыка или радио. Колесо мыши — громкость, двойной клик — вернуться в окно. Открыть вручную — Ctrl+M")
            ToggleSwitch { checked: Settings.miniOnHide; onToggled: (v) => Settings.miniOnHide = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Мини-плеер поверх других окон")
            ToggleSwitch { checked: Mini.onTop; onToggled: (v) => Mini.setOnTop(v) }
        }

        Section { id: notifySection; text: qsTr("Уведомления") }
        SettingRow {
            width: parent.width
            title: qsTr("Уведомления в углу экрана")
            hint: qsTr("Карточка с обложкой и кнопками «отметить песню» и «в любимые». Мышь над ней — не исчезает, щелчок — открыть программу, ")
                  + qsTr("колесо — громкость. Фокус у других программ не отбирает.")
            Row {
                spacing: 10
                PillButton { objectName: "notifyTestButton"; text: qsTr("Показать пример"); enabled: Settings.notifyEnabled; onClicked: Notify.test() }
                ToggleSwitch { anchors.verticalCenter: parent.verticalCenter; objectName: "notifyEnabledSwitch"
                               checked: Settings.notifyEnabled; onToggled: (v) => Settings.notifyEnabled = v }
            }
        }
        Column {
            width: parent.width
            spacing: 8
            enabled: Settings.notifyEnabled
            opacity: enabled ? 1 : 0.5
            SettingRow {
                width: parent.width
                title: qsTr("События")
                Row {
                    spacing: 6
                    PillButton { text: qsTr("Песня в эфире"); icon: "radio"; checked: Settings.notifyRadio; onClicked: Settings.notifyRadio = !Settings.notifyRadio }
                    PillButton { text: qsTr("Трек YouTube"); icon: "yt"; checked: Settings.notifyTrack; onClicked: Settings.notifyTrack = !Settings.notifyTrack }
                    PillButton { text: qsTr("Песня записана"); icon: "rec"; checked: Settings.notifyRecord; onClicked: Settings.notifyRecord = !Settings.notifyRecord }
                }
            }
            SettingRow {
                width: parent.width
                title: qsTr("Когда показывать")
                hint: Settings.notifyWhen === "always" ? qsTr("Всегда, даже когда вы смотрите в окно программы")
                    : Settings.notifyWhen === "hidden" ? qsTr("Только когда окно свёрнуто, спрятано в трей или вместо него мини-плеер")
                    : qsTr("Когда вы работаете в другой программе или окно свёрнуто")
                SelectBox {
                    objectName: "notifyWhenSelect"
                    width: 280
                    popupWidth: 300
                    options: [{ value: "inactive", label: qsTr("Когда окно не активно"), section: "" },
                              { value: "hidden", label: qsTr("Только когда окно свёрнуто"), section: "" },
                              { value: "always", label: qsTr("Всегда"), section: "" }]
                    value: Settings.notifyWhen
                    onPicked: (v) => Settings.notifyWhen = v
                }
            }
            SettingRow {
                width: parent.width
                title: qsTr("Угол экрана")
                hint: qsTr("Стопка растёт от угла. Если там мини-плеер — уведомления встанут рядом с ним, не закрывая его.")
                Row {
                    spacing: 12
                    // схема экрана: щёлкните по углу
                    Rectangle {
                        id: screenPic
                        objectName: "notifyCornerPicker"
                        width: 112; height: 70
                        radius: 6
                        color: Theme.bg1
                        border.color: Theme.line
                        Rectangle {   // панель задач
                            anchors { left: parent.left; right: parent.right; bottom: parent.bottom; margins: 1 }
                            height: 7
                            radius: 4
                            color: Theme.hl
                        }
                        Repeater {
                            model: [{ c: "tl", x: 0, y: 0 }, { c: "tr", x: 1, y: 0 }, { c: "bl", x: 0, y: 1 }, { c: "br", x: 1, y: 1 }]
                            Rectangle {
                                required property var modelData
                                readonly property bool on: Settings.notifyCorner === modelData.c
                                width: 40; height: 16
                                radius: 4
                                x: modelData.x ? screenPic.width - width - 6 : 6
                                y: modelData.y ? screenPic.height - height - 11 : 6
                                color: on ? Theme.text : (ca.containsMouse ? Theme.cardHover : Theme.card)
                                border.color: on ? Theme.text : Theme.line
                                MouseArea {
                                    id: ca
                                    anchors.fill: parent
                                    anchors.margins: -4
                                    hoverEnabled: true
                                    cursorShape: Qt.PointingHandCursor
                                    onClicked: { Settings.notifyCorner = modelData.c; Notify.test() }
                                }
                            }
                        }
                    }
                    SelectBox {
                        anchors.verticalCenter: parent.verticalCenter
                        width: 210
                        popupWidth: 240
                        options: [{ value: "primary", label: qsTr("Основной экран"), section: "" },
                                  { value: "window", label: qsTr("Экран с окном программы"), section: "" }]
                        value: Settings.notifyScreen
                        onPicked: (v) => Settings.notifyScreen = v
                    }
                }
            }
            SettingRow {
                width: parent.width
                title: qsTr("Сколько держать на экране")
                HSlider {
                    width: 240
                    from: 2; to: 20; step: 1
                    defaultValue: 6
                    value: Settings.notifyDuration
                    valueText: Math.round(value) + qsTr(" с")
                    onMoved: (v) => Settings.notifyDuration = Math.round(v)
                }
            }
            SettingRow {
                width: parent.width
                title: qsTr("Не показывать поверх игр и фильмов на весь экран")
                hint: qsTr("А также во время презентации и на заблокированном экране — так сообщает Windows")
                ToggleSwitch { checked: Settings.notifyQuiet; onToggled: (v) => Settings.notifyQuiet = v }
            }
            SettingRow {
                width: parent.width
                title: qsTr("Не показывать, пока открыт мини-плеер")
                hint: qsTr("В мини-плеере и так видно, что играет")
                ToggleSwitch { checked: Settings.notifyHideWithMini; onToggled: (v) => Settings.notifyHideWithMini = v }
            }
        }

        Section { text: qsTr("О программе") }
        Rectangle {
            width: parent.width
            height: aboutCol.implicitHeight + 32
            radius: 10
            color: Theme.card
            Column {
                id: aboutCol
                anchors.centerIn: parent
                spacing: 6
                Image {
                    objectName: "companyLogo"
                    anchors.horizontalCenter: parent.horizontalCenter
                    source: ResourcesUrl + "uroboros.png"
                    width: 150
                    height: 150
                    fillMode: Image.PreserveAspectFit
                    smooth: true
                    mipmap: true
                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        onClicked: App.openUrl(Updater.companyUrl)
                    }
                }
                Text {
                    anchors.horizontalCenter: parent.horizontalCenter
                    text: qsTr("Сделано в Uroboros Company")
                    color: Theme.text2
                    font.pixelSize: 12
                }
                Text {
                    objectName: "companyLink"
                    anchors.horizontalCenter: parent.horizontalCenter
                    text: "github.com/UroborosCompany"
                    color: Theme.text
                    font.pixelSize: 13
                    font.underline: true
                    MouseArea {
                        anchors.fill: parent
                        cursorShape: Qt.PointingHandCursor
                        onClicked: App.openUrl(Updater.companyUrl)
                    }
                }
            }
        }
        SettingRow {
            width: parent.width
            title: "RadioFill DL " + App.version
            hint: qsTr("Каталог станций — radio-browser.info. YouTube Music — ytmusicapi и yt-dlp. Воспроизведение — libmpv.\nДанные: ") + App.dataDir
            PillButton { icon: "folder"; text: qsTr("Открыть папку"); onClicked: App.openDataDir() }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Обновлять программу автоматически")
            hint: Updater.canInstall
                  ? qsTr("Раз в сутки проверяет GitHub, скачивает новую версию и тихо ставит её при выходе из программы")
                  : qsTr("Раз в сутки проверяет GitHub и сообщает о новой версии. Сама ставится только версия из установщика")
            ToggleSwitch { checked: Settings.autoUpdateApp; onToggled: (v) => Settings.autoUpdateApp = v }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Обновления программы")
            hint: Updater.status || qsTr("Все версии: ") + "github.com/UroborosCompany/radiofill-dl"
            Row {
                spacing: 8
                PillButton {
                    visible: Updater.available !== "" && !Updater.canInstall
                    icon: "download"
                    text: qsTr("Скачать")
                    onClicked: Updater.openReleases()
                }
                PillButton {
                    objectName: "checkUpdates"
                    enabled: !Updater.busy
                    text: qsTr("Проверить обновления")
                    onClicked: Updater.check()
                }
            }
        }
        SettingRow {
            width: parent.width
            title: qsTr("Горячие клавиши")
            hint: qsTr("Пробел — пауза · ↑/↓ — громкость ±1 % (Shift ±5 %, Ctrl ±0,5 %) · M — без звука · E — эквалайзер · Ctrl+F — поиск · L — текст песни\n")
                  + qsTr("Треки YouTube: ←/→ — перемотка ±5 с (Shift ±30 с) · 0…9 — к 0…90 % · Home — в начало · Ctrl+←/→ — пред./след. трек · ")
                  + qsTr("Q — очередь · S — перемешать · R — повтор · Ctrl+D — ♡ · Ctrl+B — отметить песню из эфира · Ctrl+R — запись\nCtrl+I — что это за песня? · Ctrl+M — мини-плеер · Ctrl+1…9 — разделы · Alt+← — назад")
        }
    }
}
