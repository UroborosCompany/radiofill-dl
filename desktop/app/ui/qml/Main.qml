import QtQuick
import QtQuick.Controls
import QtQuick.Layouts
import "components"
import "pages"

ApplicationWindow {
    id: win
    width: 1320
    height: 840
    minimumWidth: 1080
    minimumHeight: 640
    visible: true
    title: "RadioFill DL"
    font.family: App.fontFamily
    color: Theme.bg2

    property string page: "home"
    readonly property var pageIndex: ({ home: 0, search: 1, browse: 2, favorites: 3, history: 4, settings: 5,
                                        youtube: 6, detail: 7, playlists: 8, heard: 9,
                                        recordings: 10 })
    property var backStack: []
    property bool lyricsOpen: false     // текст песни поверх центральной части (этап 4)
    function toggleLyrics() { lyricsOpen = !lyricsOpen }
    readonly property bool rightVisible: Settings.rightPanel && width >= 1180

    function navigate(p, args) {
        lyricsOpen = false
        if (p !== page && !(args && args.noHistory)) {
            var st = backStack.slice(-30)
            st.push(page)
            backStack = st
        }
        page = p
        if (p === "browse") {
            if (args && Object.keys(args).length) {
                var f = { kind: "top", country: "", tag: "", language: "", codec: "", bitrateMin: 0 }
                for (var k in args) f[k] = args[k]
                browsePage.filters = f
                browsePage.apply({})
            }
            browsePage.ensureLoaded()
        } else if (p === "history" && args && args.tab) {
            historyPage.tab = args.tab
        } else if (p === "search") {
            searchField.forceActiveFocus()
        }
    }
    function goBack() {
        if (!backStack.length) { navigate("youtube", { noHistory: true }); return }
        var st = backStack.slice()
        var p = st.pop()
        backStack = st
        page = p
    }
    function runSearch(t) {
        searchTimer.stop()
        searchPage.pendingText = t
        if (YT.isLink(t)) return
        Radio.search(t)
        YT.search(t)
    }
    function seekBy(sec) { if (Player.canSeek) Player.seekRelative(sec) }
    function newPlaylistWith(tracks) {
        nameDlg.ask(qsTr("Новый плейлист"), "", qsTr("Создать"), function (name) {
            var err = Playlists.validateName(name)
            if (err) return err
            if (tracks && tracks.length) Playlists.createWithTracks(name, tracks)
            else Playlists.createPlaylist(name)
            return ""
        })
    }
    function openSchedule(id) { scheduleDlg.show(id || 0) }
    function showRecordSettings() { navigate("settings", {}); settingsPage.showRecording() }
    function openStage(what, stage) {
        toast.show(what + qsTr(" — появится на этапе ") + stage + qsTr(" разработки"))
    }
    function textInputFocused() {
        var it = win.activeFocusItem
        return !!it && it.hasOwnProperty("cursorPosition") && it.visible
    }

    // ---------- фон: серый градиент ----------
    background: Rectangle {
        gradient: Gradient {
            GradientStop { position: 0; color: Theme.bg1 }
            GradientStop { position: 1; color: Theme.bg2 }
        }
    }

    // ---------- закрытие окна ----------
    onClosing: (close) => {
        close.accepted = false
        // играет музыка — вместо закрытия показываем мини-плеер (этап 5.3)
        if (Settings.miniOnHide && Player.isPlaying) {
            Mini.open()
            return
        }
        if (Settings.closeToTray && App.trayAvailable) {
            win.hide()
            App.windowHidden()
        } else {
            App.quit()
        }
    }

    Sidebar {
        id: sidebar
        anchors { left: parent.left; top: parent.top; bottom: playerBar.top }
        width: 236
        page: win.page
        onNavigate: (p) => win.navigate(p, {})
        onOpenStage: (w, s) => win.openStage(w, s)
    }

    RightPanel {
        id: rightPanel
        visible: win.rightVisible
        anchors { right: parent.right; top: parent.top; bottom: playerBar.top }
        width: visible ? 280 : 0
        onCloseRequested: Settings.rightPanel = false
    }

    // ---------- центральная часть ----------
    Item {
        id: main
        anchors { left: sidebar.right; right: rightPanel.left; top: parent.top; bottom: playerBar.top }
        clip: true

        // строка поиска (как .top/.search в макете)
        Item {
            id: topBar
            visible: !win.lyricsOpen
            anchors { left: parent.left; right: parent.right; top: parent.top; leftMargin: 26; rightMargin: 26; topMargin: 18 }
            height: 42
            Rectangle {
                anchors.fill: parent
                radius: 21
                color: Theme.card
                border.color: searchField.activeFocus ? Theme.text2 : Theme.line
                Icon {
                    id: sIcon
                    x: 16
                    anchors.verticalCenter: parent.verticalCenter
                    name: "search"
                    size: 17
                    color: Theme.text2
                }
                TextField {
                    id: searchField
                    anchors { left: sIcon.right; right: clearBtn.left; top: parent.top; bottom: parent.bottom; leftMargin: 6 }
                    placeholderText: qsTr("Треки, исполнители, альбомы, радиостанции или ссылка YouTube…  (Ctrl+F)")
                    placeholderTextColor: Theme.text2
                    color: Theme.text
                    font.pixelSize: 14
                    selectByMouse: true
                    background: Item {}
                    onTextEdited: {
                        if (win.page !== "search") win.navigate("search", {})
                        searchPage.pendingText = text
                        searchTimer.restart()
                    }
                    onAccepted: {
                        if (YT.isLink(text)) { searchTimer.stop(); if (YT.openLink(text)) { text = ""; searchPage.pendingText = "" } }
                        else win.runSearch(text)
                    }
                    Keys.onEscapePressed: { text = ""; win.runSearch(""); focus = false }
                }
                IconButton {
                    id: clearBtn
                    anchors { right: parent.right; rightMargin: 8; verticalCenter: parent.verticalCenter }
                    visible: searchField.text !== ""
                    width: visible ? implicitWidth : 0
                    icon: "close"; iconSize: 14
                    onClicked: { searchField.text = ""; win.runSearch(""); searchField.forceActiveFocus() }
                }
            }
            Timer {
                id: searchTimer
                interval: 380
                onTriggered: win.runSearch(searchField.text)
            }
        }

        StackLayout {
            id: stack
            visible: !win.lyricsOpen
            anchors { left: parent.left; right: parent.right; top: topBar.bottom; bottom: parent.bottom; topMargin: 22 }
            currentIndex: win.pageIndex[win.page]

            HomePage { onNavigate: (p, a) => win.navigate(p, a) }
            SearchPage {
                id: searchPage
                objectName: "searchPage"
                onSearchFor: (t) => { searchField.text = t; win.runSearch(t) }
            }
            BrowsePage { id: browsePage }
            FavoritesPage { onNavigate: (p, a) => win.navigate(p, a) }
            HistoryPage { id: historyPage }
            SettingsPage { id: settingsPage; onOpenAlarms: alarmDlg.show(0) }
            YouTubePage { id: youtubePage }
            DetailPage {
                id: detailPage
                onBack: win.goBack()
                onRenameLocal: (pid, name) => nameDlg.ask(qsTr("Переименовать плейлист"), name, qsTr("Сохранить"),
                                                          function (n) { return Playlists.renamePlaylist(pid, n) })
            }
            PlaylistsPage { id: playlistsPage; onCreateRequested: win.newPlaylistWith([]) }
            HeardPage { id: heardPage }
            RecordingsPage {
                id: recordingsPage
                onScheduleRequested: (id) => scheduleDlg.show(id)
                onRenameRequested: (rid, name) => nameDlg.ask(qsTr("Переименовать запись"), name, qsTr("Сохранить"),
                                                              function (n) { return Rec.rename(rid, n) })
            }
        }

        LyricsView {
            id: lyricsView
            objectName: "lyricsView"
            anchors.fill: parent
            visible: win.lyricsOpen
            onCloseRequested: win.lyricsOpen = false
            onOpenSearch: lyricsSearch.show()
        }
    }

    PlayerBar {
        id: playerBar
        anchors { left: parent.left; right: parent.right; bottom: parent.bottom }
        onOpenStage: (w, s) => win.openStage(w, s)
        onToggleRightPanel: Settings.rightPanel = !Settings.rightPanel
        onToggleEq: eqPopup.toggle()
        onToggleQueue: queuePanel.toggle()
        onToggleLyrics: win.toggleLyrics()
        onOpenAlarms: alarmDlg.show(0)
        onRecMenuRequested: recMenu.popup()
        queueOpen: queuePanel.visible
        lyricsOpen: win.lyricsOpen
    }

    QueuePanel {
        id: queuePanel
        x: win.width - width - 18
        y: playerBar.y - height - 10
        height: Math.min(560, win.height - playerBar.height - 60)
    }

    NameDialog { id: nameDlg }
    ScheduleDialog { id: scheduleDlg }

    // ---------- ⏺ правый клик: режим записи текущей станции ----------
    Menu {
        id: recMenu
        padding: 6
        background: Rectangle { implicitWidth: 290; color: Theme.popup; radius: 10; border.color: Theme.line }
        MenuEntry {
            visible: Rec.currentActive; height: visible ? implicitHeight : 0
            iconName: "stop"; text: qsTr("Остановить запись"); onTriggered: Rec.toggleCurrent()
        }
        MenuEntry {
            visible: !Rec.currentActive; height: visible ? implicitHeight : 0
            iconName: "rec"; text: qsTr("Записать весь эфир"); onTriggered: Rec.startCurrent("full")
        }
        MenuEntry {
            visible: !Rec.currentActive; height: visible ? implicitHeight : 0
            iconName: "note"; text: qsTr("Записать по песням"); onTriggered: Rec.startCurrent("songs")
        }
        MenuEntry {
            visible: !Rec.currentActive; height: visible ? implicitHeight : 0
            iconName: "star"; text: qsTr("Записывать только отмеченные"); onTriggered: Rec.startCurrent("starred")
        }
        MenuSeparator { contentItem: Rectangle { implicitHeight: 1; color: Theme.line } }
        MenuEntry { iconName: "clock"; text: qsTr("Запись по расписанию…"); onTriggered: scheduleDlg.show(0) }
        MenuEntry { iconName: "recdisk"; text: qsTr("Открыть «Записи»"); onTriggered: win.navigate("recordings", {}) }
    }
    LyricsSearchDialog { id: lyricsSearch }
    Binding { target: Lyrics; property: "active"; value: win.lyricsOpen }

    EqPopup {
        id: eqPopup
        x: win.width - width - 18
        y: playerBar.y - height - 10
        onOpenSoundSettings: { win.navigate("settings", {}); settingsPage.showSound() }
    }

    // ---------- этап 5.3: будильник, мини-плеер ----------
    AlarmDialog { id: alarmDlg }
    AlarmRing { id: alarmRing }
    MiniPlayer { id: miniPlayer }

    // ---------- этап 6: уведомления в углу экрана (три окна-слота) ----------
    NotificationWindow { slot: 0 }
    NotificationWindow { slot: 1 }
    NotificationWindow { slot: 2 }

    // ---------- этап 7.2: «Что это за песня?» ----------
    RecognizeCard {
        id: recognizeCard
        x: 18
        y: playerBar.y - height - 10
        z: 50
        onOpenLyrics: { Recognize.dismiss(); win.lyricsOpen = true }
    }

    Toast {
        id: toast
        anchors.horizontalCenter: parent.horizontalCenter
        anchors.bottom: playerBar.top
        anchors.bottomMargin: 18
        z: 100
    }

    // ---------- контекстное меню станции ----------
    Menu {
        id: stationMenu
        property var st: ({})
        readonly property bool fav: !!st.uuid && Library.favoritesModel.count >= 0 && Library.isFavorite(st.uuid)
        delegate: MenuEntry { iconName: "rec" }   // пункт-подменю «Записать»
        padding: 6
        background: Rectangle {
            implicitWidth: 270
            color: Theme.popup
            radius: 10
            border.color: Theme.line
        }
        MenuEntry {
            iconName: "play"
            text: qsTr("Слушать")
            onTriggered: Player.playStation(stationMenu.st)
        }
        MenuEntry {
            iconName: stationMenu.fav ? "heartFill" : "heart"
            text: stationMenu.fav ? qsTr("Убрать из «Мои станции»") : qsTr("Добавить в «Мои станции»")
            enabled: !!stationMenu.st.uuid
            onTriggered: Library.toggleFavorite(stationMenu.st)
        }
        MenuSeparator {
            contentItem: Rectangle { implicitHeight: 1; color: Theme.line }
        }
        MenuEntry {
            readonly property bool rec: Rec.activeCount >= 0 && Rec.isRecording(stationMenu.st)
            visible: rec; height: visible ? implicitHeight : 0
            iconName: "stop"
            text: qsTr("Остановить запись")
            onTriggered: Rec.stopStation(stationMenu.st)
        }
        Menu {
            id: stRecMenu
            title: qsTr("Записать")
            enabled: !(Rec.activeCount >= 0 && Rec.isRecording(stationMenu.st))
            padding: 6
            background: Rectangle { implicitWidth: 250; color: Theme.popup; radius: 10; border.color: Theme.line }
            MenuEntry { iconName: "rec"; text: qsTr("Весь эфир"); onTriggered: Rec.startStation(stationMenu.st, "full") }
            MenuEntry { iconName: "note"; text: qsTr("По песням"); onTriggered: Rec.startStation(stationMenu.st, "songs") }
            MenuEntry { iconName: "star"; text: qsTr("Только отмеченные"); onTriggered: Rec.startStation(stationMenu.st, "starred") }
        }
        MenuSeparator {
            contentItem: Rectangle { implicitHeight: 1; color: Theme.line }
        }
        MenuEntry {
            iconName: "globe"
            text: qsTr("Сайт станции")
            enabled: !!stationMenu.st.homepage
            onTriggered: App.openUrl(stationMenu.st.homepage)
        }
        MenuEntry {
            iconName: "copy"
            text: qsTr("Копировать ссылку на поток")
            onTriggered: App.copyText(stationMenu.st.url)
        }
        MenuEntry {
            iconName: "thumb"
            text: qsTr("Проголосовать за станцию")
            enabled: !!stationMenu.st.uuid
            onTriggered: Radio.vote(stationMenu.st.uuid)
        }
        MenuSeparator {
            contentItem: Rectangle { implicitHeight: 1; color: Theme.line }
        }
        MenuEntry {
            readonly property bool onAir: !!stationMenu.st.uuid && stationMenu.st.uuid === Player.station.uuid
                                          && !Player.isTrack && Player.hasSong
            iconName: "yt"
            text: onAir ? qsTr("Включить песню из эфира на YouTube") : qsTr("Песня из эфира на YouTube (станция не играет)")
            enabled: onAir
            onTriggered: Heard.playCurrent()
        }
        MenuEntry {
            readonly property bool onAir: !!stationMenu.st.uuid && stationMenu.st.uuid === Player.station.uuid
                                          && !Player.isTrack && Player.hasSong
            visible: onAir
            height: visible ? implicitHeight : 0
            iconName: Heard.currentStarred ? "starFill" : "star"
            text: Heard.currentStarred ? qsTr("Убрать песню из «Услышано на радио»") : qsTr("Отметить песню из эфира")
            onTriggered: Heard.toggleCurrent()
        }
    }

    // ---------- меню песни из эфира (история, «Недавно в эфире», «Услышано на радио») ----------
    Menu {
        id: songMenu
        property var it: ({})
        readonly property bool starred: Heard.rev >= 0 && !!it.title && Heard.isStarred(it.artist || "", it.title || "")
        padding: 6
        MenuEntry { iconName: "yt"; text: qsTr("Включить на YouTube"); onTriggered: Heard.play(songMenu.it.artist || "", songMenu.it.title || "") }
        MenuEntry {
            iconName: songMenu.starred ? "starFill" : "star"
            text: songMenu.starred ? qsTr("Убрать из «Услышано на радио»") : qsTr("В «Услышано на радио»")
            onTriggered: Heard.toggle(songMenu.it.artist || "", songMenu.it.title || "", songMenu.it.station || "", songMenu.it.stationUuid || "")
        }
        MenuEntry {
            iconName: "search"
            text: qsTr("Найти в поиске")
            onTriggered: { var q = songMenu.it.text || ((songMenu.it.artist || "") + " " + (songMenu.it.title || ""))
                           win.navigate("search", {}); searchField.text = q; win.runSearch(q) }
        }
        MenuEntry { iconName: "copy"; text: qsTr("Копировать название"); onTriggered: App.copyText(songMenu.it.text || songMenu.it.title) }
    }

    // ---------- контекстное меню трека ----------
    Menu {
        id: trackMenu
        property var t: ({})
        property var ctx: ({})
        readonly property bool liked: Playlists.likedRev >= 0 && !!t.videoId && Playlists.isLiked(t.videoId)
        readonly property bool ytm: Account.signedIn && Account.isYouTubeTrack(t)
        padding: 6
        delegate: MenuEntry { iconName: "playlistAdd" }   // пункт-подменю «Добавить в плейлист»
        background: Rectangle { implicitWidth: 270; color: Theme.popup; radius: 10; border.color: Theme.line }
        MenuEntry { iconName: "play"; text: qsTr("Слушать"); visible: !trackMenu.ctx.fromPlayer; height: visible ? implicitHeight : 0
                    onTriggered: trackMenu.ctx.queuePos !== undefined ? Player.playQueueAt(trackMenu.ctx.queuePos) : Player.playTrack(trackMenu.t) }
        MenuEntry { iconName: "playNext"; text: qsTr("Играть следующим"); onTriggered: Player.playNext([trackMenu.t]) }
        MenuEntry { iconName: "playlistAdd"; text: qsTr("Добавить в очередь"); onTriggered: Player.addToQueue([trackMenu.t]) }
        MenuEntry { iconName: "mix"; text: qsTr("Микс по этому треку"); onTriggered: YT.startMix(trackMenu.t) }
        MenuSeparator { contentItem: Rectangle { implicitHeight: 1; color: Theme.line } }
        MenuEntry {
            iconName: trackMenu.liked ? "heartFill" : "heart"
            text: trackMenu.liked ? qsTr("Убрать из «Любимые треки»") : qsTr("Добавить в «Любимые треки»")
            onTriggered: Playlists.toggleLike(trackMenu.t)
        }
        Menu {
            id: addToMenu
            objectName: "addToMenu"
            title: qsTr("Добавить в плейлист")
            delegate: MenuEntry { iconName: "list" }
            padding: 6
            background: Rectangle { implicitWidth: 310; color: Theme.popup; radius: 10; border.color: Theme.line }
            MenuEntry { iconName: "plus"; text: qsTr("Новый плейлист…"); onTriggered: win.newPlaylistWith([trackMenu.t]) }
            MenuSeparator { contentItem: Rectangle { implicitHeight: 1; color: Theme.line } }
            Instantiator {
                model: Playlists.playlistsModel
                delegate: MenuEntry {
                    required property var model
                    implicitWidth: 310
                    iconName: "list"
                    text: model.name
                    onTriggered: Playlists.addTracks(model.id, [trackMenu.t])
                }
                onObjectAdded: (index, object) => addToMenu.insertItem(index + 2, object)
                onObjectRemoved: (index, object) => addToMenu.removeItem(object)
            }
            // этап 7.3: свои плейлисты в аккаунте YouTube Music
            MenuSeparator {
                visible: trackMenu.ytm; height: visible ? implicitHeight : 0
                contentItem: Rectangle { implicitHeight: 1; color: Theme.line }
            }
            MenuEntry {
                visible: trackMenu.ytm; height: visible ? implicitHeight : 0
                iconName: "yt"
                text: qsTr("Новый плейлист на YouTube Music…")
                onTriggered: { var t = trackMenu.t
                               nameDlg.ask(qsTr("Новый плейлист на YouTube Music"), "", qsTr("Создать"), function (name) {
                                   if (!name || !name.trim()) return qsTr("Введите название")
                                   Account.createPlaylist(name, [t]); return "" }) }
            }
            Instantiator {
                model: Account.myPlaylists
                delegate: MenuEntry {
                    required property var modelData
                    implicitWidth: 310
                    visible: trackMenu.ytm; height: visible ? implicitHeight : 0
                    iconName: "yt"
                    text: modelData.title
                    onTriggered: Account.addToPlaylist(modelData.browseId, modelData.title, [trackMenu.t])
                }
                onObjectAdded: (index, object) => addToMenu.addItem(object)
                onObjectRemoved: (index, object) => addToMenu.removeItem(object)
            }
        }
        MenuEntry {
            iconName: "close"
            text: qsTr("Убрать из этого плейлиста")
            visible: !!trackMenu.ctx.localId
            height: visible ? implicitHeight : 0
            onTriggered: Playlists.removeTrack(trackMenu.ctx.localId, trackMenu.ctx.rowId)
        }
        MenuEntry {
            iconName: "close"
            text: qsTr("Убрать из очереди")
            visible: trackMenu.ctx.queuePos !== undefined && trackMenu.ctx.queuePos !== Player.queueIndex
            height: visible ? implicitHeight : 0
            onTriggered: Player.removeFromQueue(trackMenu.ctx.queuePos)
        }
        MenuSeparator { contentItem: Rectangle { implicitHeight: 1; color: Theme.line } }
        MenuEntry {
            iconName: "disc"
            text: qsTr("Перейти к альбому")
            enabled: !!trackMenu.t.albumId
            onTriggered: YT.open("album", trackMenu.t.albumId, trackMenu.t.album || "")
        }
        MenuEntry {
            iconName: "user"
            text: qsTr("Перейти к исполнителю")
            enabled: !!trackMenu.t.artistId
            onTriggered: YT.open("artist", trackMenu.t.artistId, trackMenu.t.artist || "")
        }
        MenuSeparator { contentItem: Rectangle { implicitHeight: 1; color: Theme.line } }
        MenuEntry { iconName: "copy"; text: qsTr("Копировать ссылку"); onTriggered: App.copyText("https://music.youtube.com/watch?v=" + trackMenu.t.videoId) }
        MenuEntry { iconName: "external"; text: qsTr("Открыть на YouTube"); onTriggered: App.openUrl("https://www.youtube.com/watch?v=" + trackMenu.t.videoId) }
    }

    // ---------- меню альбома / плейлиста / исполнителя ----------
    Menu {
        id: mediaMenu
        property var it: ({})
        readonly property bool local: it.kind === "local"
        padding: 6
        background: Rectangle { implicitWidth: 260; color: Theme.popup; radius: 10; border.color: Theme.line }
        MenuEntry {
            iconName: "play"
            text: mediaMenu.it.kind === "artist" ? qsTr("Радио исполнителя") : qsTr("Слушать")
            onTriggered: mediaMenu.local ? YT.playLocal(String(mediaMenu.it.id)) : YT.playItem(mediaMenu.it)
        }
        MenuEntry {
            iconName: "chevronRight"
            text: qsTr("Открыть")
            onTriggered: mediaMenu.local ? YT.open("local", String(mediaMenu.it.id), mediaMenu.it.title) : YT.openItem(mediaMenu.it)
        }
        MenuEntry {
            iconName: "edit"; text: qsTr("Переименовать")
            visible: mediaMenu.local; height: visible ? implicitHeight : 0
            onTriggered: { var pid = mediaMenu.it.id
                           nameDlg.ask(qsTr("Переименовать плейлист"), mediaMenu.it.title, qsTr("Сохранить"), function (n) { return Playlists.renamePlaylist(pid, n) }) }
        }
        MenuEntry {
            iconName: "trash"; text: qsTr("Удалить плейлист")
            visible: mediaMenu.local; height: visible ? implicitHeight : 0
            onTriggered: Playlists.deletePlaylist(mediaMenu.it.id)
        }
        MenuEntry {
            iconName: "copy"; text: qsTr("Копировать ссылку")
            visible: !mediaMenu.local; height: visible ? implicitHeight : 0
            onTriggered: App.copyText(mediaMenu.it.kind === "artist" ? "https://music.youtube.com/channel/" + mediaMenu.it.browseId
                                      : mediaMenu.it.kind === "album" ? "https://music.youtube.com/browse/" + mediaMenu.it.browseId
                                      : "https://music.youtube.com/playlist?list=" + mediaMenu.it.browseId)
        }
    }

    Connections {
        target: App
        function onToastRequested(text) { toast.show(text) }
        function onStationMenuRequested(st) {
            stationMenu.st = st
            stationMenu.popup()
        }
        function onTrackMenuRequested(t, ctx) {
            trackMenu.t = t
            trackMenu.ctx = ctx || {}
            trackMenu.popup()
        }
        function onMediaMenuRequested(it) {
            mediaMenu.it = it
            mediaMenu.popup()
        }
        function onPageRequested(p) { win.navigate(p, {}) }
        function onSongMenuRequested(it) {
            songMenu.it = it
            songMenu.popup()
        }
    }
    Connections {
        target: Heard
        function onSearchRequested(q) { win.navigate("search", {}); searchField.text = q; win.runSearch(q) }
    }
    Connections {
        target: YT
        function onPageRequested() { if (win.page !== "detail") win.navigate("detail", {}) }
    }

    // ---------- горячие клавиши ----------
    Shortcut { sequence: "Space"; enabled: !win.textInputFocused(); onActivated: Player.toggle() }
    Shortcut { sequence: "Media Play"; onActivated: Media.mediaKey("toggle") }
    Shortcut { sequence: "Toggle Media Play/Pause"; onActivated: Media.mediaKey("toggle") }
    Shortcut { sequence: "Media Stop"; onActivated: Media.mediaKey("stop") }
    Shortcut { sequence: "Ctrl+M"; onActivated: Mini.open() }
    Shortcut { sequence: "M"; enabled: !win.textInputFocused(); onActivated: Player.toggleMute() }
    Shortcut { sequence: "Up"; enabled: !win.textInputFocused(); onActivated: Player.stepVolume(1) }
    Shortcut { sequence: "Down"; enabled: !win.textInputFocused(); onActivated: Player.stepVolume(-1) }
    Shortcut { sequence: "Shift+Up"; enabled: !win.textInputFocused(); onActivated: Player.stepVolume(5) }
    Shortcut { sequence: "Shift+Down"; enabled: !win.textInputFocused(); onActivated: Player.stepVolume(-5) }
    Shortcut { sequence: "Ctrl+Up"; enabled: !win.textInputFocused(); onActivated: Player.stepVolume(0.5) }
    Shortcut { sequence: "Ctrl+Down"; enabled: !win.textInputFocused(); onActivated: Player.stepVolume(-0.5) }
    Shortcut { sequence: "Ctrl+F"; onActivated: { win.lyricsOpen = false; win.page = "search"; searchField.forceActiveFocus(); searchField.selectAll() } }
    Shortcut { sequence: "Ctrl+1"; onActivated: win.navigate("home", {}) }
    Shortcut { sequence: "Ctrl+2"; onActivated: win.navigate("browse", {}) }
    Shortcut { sequence: "Ctrl+3"; onActivated: win.navigate("favorites", {}) }
    Shortcut { sequence: "Ctrl+4"; onActivated: win.navigate("history", {}) }
    Shortcut { sequence: "Ctrl+5"; onActivated: win.navigate("settings", {}) }
    Shortcut { sequence: "Ctrl+D"; onActivated: Player.isTrack ? Player.toggleLike() : Player.toggleFavorite() }
    Shortcut { sequence: "Ctrl+6"; onActivated: win.navigate("youtube", {}) }
    Shortcut { sequence: "Ctrl+7"; onActivated: win.navigate("playlists", {}) }
    Shortcut { sequence: "Ctrl+8"; onActivated: win.navigate("heard", {}) }
    Shortcut { sequence: "Ctrl+B"; onActivated: Heard.toggleCurrent() }
    Shortcut { sequence: "Ctrl+R"; onActivated: Rec.toggleCurrent() }
    Shortcut { sequence: "Ctrl+I"; onActivated: Recognize.busy ? Recognize.stop() : Recognize.start() }
    Shortcut { sequence: "Ctrl+9"; onActivated: win.navigate("recordings", {}) }
    Shortcut { sequence: "Alt+Left"; onActivated: win.goBack() }
    Shortcut { sequence: "Back"; onActivated: win.goBack() }
    // перемотка (ТЗ §6.1)
    Shortcut { sequence: "Right"; enabled: !win.textInputFocused() && Player.canSeek; onActivated: win.seekBy(5) }
    Shortcut { sequence: "Left"; enabled: !win.textInputFocused() && Player.canSeek; onActivated: win.seekBy(-5) }
    Shortcut { sequence: "Shift+Right"; enabled: !win.textInputFocused() && Player.canSeek; onActivated: win.seekBy(30) }
    Shortcut { sequence: "Shift+Left"; enabled: !win.textInputFocused() && Player.canSeek; onActivated: win.seekBy(-30) }
    Shortcut { sequence: "Home"; enabled: !win.textInputFocused() && Player.canSeek; onActivated: Player.seek(0) }
    Item {
        Repeater {
            model: 10
            Item {
                required property int index
                Shortcut {
                    sequence: String(index)
                    enabled: !win.textInputFocused() && Player.canSeek
                    onActivated: Player.seekFraction(index / 10)
                }
            }
        }
    }
    Shortcut { sequence: "Q"; enabled: !win.textInputFocused(); onActivated: queuePanel.toggle() }
    Shortcut { sequence: "Media Next"; onActivated: Media.mediaKey("next") }
    Shortcut { sequence: "Media Previous"; onActivated: Media.mediaKey("prev") }
    Shortcut { sequence: "Ctrl+Right"; enabled: !win.textInputFocused(); onActivated: Player.next() }
    Shortcut { sequence: "Ctrl+Left"; enabled: !win.textInputFocused(); onActivated: Player.prev() }
    Shortcut { sequence: "S"; enabled: !win.textInputFocused() && Player.isTrack; onActivated: Player.toggleShuffle() }
    Shortcut { sequence: "R"; enabled: !win.textInputFocused() && Player.isTrack; onActivated: Player.cycleRepeat() }
    Shortcut { sequence: "E"; enabled: !win.textInputFocused(); onActivated: eqPopup.toggle() }
    Shortcut { sequence: "Ctrl+Q"; onActivated: App.quit() }
    // текст песни (ТЗ §7)
    Shortcut { sequence: "L"; enabled: !win.textInputFocused(); onActivated: win.toggleLyrics() }
    Shortcut { sequence: "Escape"; enabled: win.lyricsOpen && !win.textInputFocused() && !lyricsSearch.visible
               onActivated: win.lyricsOpen = false }

    Component.onCompleted: Radio.loadHome()
}
