# Политика конфиденциальности TypeFlow / TypeFlow Privacy Policy

**Дата вступления в силу / Effective Date:** 30 декабря 2026 г.  
**Приложение / Application:** TypeFlow (`com.typeflow.keyboard`)  
**Разработчик / Developer:** TypeFlow Labs (`https://github.com/typeflow-labs`)

---

## 1. Главное правило: 100% офлайн, 0 байт передачи данных (RU)

Клавиатура **TypeFlow** (`com.typeflow.keyboard`) разработана по принципу абсолютной локальной приватности:

1. **Отсутствие доступа к сети Интернет**: приложение **не запрашивает и не содержит** системного разрешения `android.permission.INTERNET` в своём манифесте (`AndroidManifest.xml`). Клавиатура технически не способна устанавливать сетевые соединения, отправлять телеметрию, аналитику, отчёты о сбоях, нажатия клавиш, историю буфера обмена или пользовательские словари на какие-либо внешние серверы.
2. **Локальная обработка и обучение на устройстве**: декодирование касаний и непрерывных росчерков (свайпов), контекстное исправление опечаток, адаптация языковой модели (`Ada-LoRA-TTT`), очистка ссылок от трекинговых параметров и импорт пользовательского словаря выполняются **исключительно локально** на процессоре вашего устройства.
3. **Хранение личного словаря и буфера обмена**:
   - Персональная капсула адаптации (`neural_user_profile_live.nup`) и история буфера обмена хранятся только во внутренней защищённой директории приложения (`Device Protected / App-private storage`) на вашем смартфоне и удаляются системой Android при удалении приложения.
   - Пароли и секреты, помеченные системным флагом `ClipDescription.EXTRA_IS_SENSITIVE`, никогда не записываются на постоянный накопитель (SQLite), маскируются и автоматически стираются из оперативной памяти не позднее чем через 60 секунд.
   - В режиме **Инкогнито** запись истории буфера обмена, перехват новых скриншотов и адаптация пользовательского словаря полностью приостанавливаются.
4. **Использование запрашиваемых системных разрешений Android** (все разрешения необязательны и запрашиваются только по инициативе пользователя):
   - `VIBRATE` — тактильный виброотклик при нажатии клавиш.
   - `RECEIVE_BOOT_COMPLETED` — корректный запуск службы метода ввода после перезагрузки устройства (Direct Boot).
   - `READ_MEDIA_IMAGES` / `READ_MEDIA_VISUAL_USER_SELECTED` / `READ_EXTERNAL_STORAGE` (до Android 12) — опциональное отображение недавно сделанных пользователем скриншотов в буфере обмена клавиатуры для быстрой вставки в чаты. Файлы никуда не передаются по сети.
   - `READ_CONTACTS` — опциональное подхватывание имён из телефонной книги для предотвращения ошибочной автозамены имён собеседников (включается только пользователем в настройках словарей).
   - `READ_USER_DICTIONARY` / `WRITE_USER_DICTIONARY` — совместимость со стандартным системным пользовательским словарём Android.
5. **Добровольный экспорт резервных копий и открытого датасета (`Opt-in`)**:
   - Создание файла резервной копии словаря (`.nup`) или архива анонимных координат касаний (`.zip` при явно включённом пользователем режиме *«Сбор датасета движений (Opt-in)»*) сохраняет файл только локально или открывает стандартное системное меню Android «Поделиться» по прямому нажатию пользователя. Автоматическая отправка каких-либо файлов отсутствует.
6. **Сторонние SDK, реклама и трекеры**: в приложении **отсутствуют** рекламные, аналитические, платёжные и трекинговые SDK третьих лиц (`0` трекеров).

По вопросам, связанным с политикой конфиденциальности и открытым исходным кодом, вы можете обратиться через репозиторий проекта: https://github.com/typeflow-labs/typeflow/issues

---

## 2. English Summary (Privacy Guarantee)

**TypeFlow** (`com.typeflow.keyboard`) operates strictly offline on your device:

- **Zero Network Access**: TypeFlow does **not** declare `android.permission.INTERNET`. No keystrokes, swipe trajectories, clipboard entries, images, contacts, or crash logs ever leave your device.
- **100% On-Device AI & Storage**: All neural language modeling, gesture decoding, link cleaning, and personal dictionary adaptation (`Ada-LoRA-TTT`) execute locally in app-private storage. Sensitive password clips (`EXTRA_IS_SENSITIVE`) are kept in volatile RAM only (max 60 seconds) and never written to disk; Incognito mode freezes all learning and clipboard recording.
- **Zero Trackers or Ads**: TypeFlow contains zero third-party analytics, telemetry, or advertising SDKs. Any backup (`.nup`) or optional opt-in touch trajectory export (`.zip`) is triggered exclusively by an explicit user action via Android's native file picker or Share Sheet.
