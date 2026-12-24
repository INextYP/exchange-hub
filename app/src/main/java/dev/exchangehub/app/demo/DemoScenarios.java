package dev.exchangehub.app.demo;

import dev.exchangehub.app.tasks.OperationType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The catalogue of one-button demo scenarios (H21) and the concrete fault values, all in one place. The values are chosen
 * for the timings of the demo profile: app read timeout 5 s, first retry pause 2 s, result timeout 10 min, so that each
 * scenario can be followed live in a couple of minutes.
 */
final class DemoScenarios {

    /** The initiator the demo tasks belong to. */
    static final String DEMO_INITIATOR = "initiator1";
    /** Added to the app's read timeout (H25), so the answer to the submit is really lost whatever the timeout is configured to. */
    static final long LOSE_RESPONSE_MARGIN_MS = 1_000;
    /** A few seconds: long enough to see «Принято внешней системой» with the hint, short enough for the 5-minute walk (H27). */
    static final int RESULT_DELAY_MS = 15_000;
    /** Long enough for the operator to close the task manually before the real result arrives. */
    static final int EXECUTION_DELAY_MANUAL_CLOSE_MS = 120_000;
    /** Long enough to see «Принято» and press «forget» before the operation would execute. */
    static final int EXECUTION_DELAY_MISSING_MS = 300_000;

    record Scenario(String id, String title, String decision, String description, List<String> watch,
                    Map<String, Object> faults, boolean createsTask, String message) { }

    private static final List<Scenario> ALL = List.of(
            new Scenario("LOST_RESPONSE", "Потерян ответ после исполнения", "D03",
                    "Внешняя система выполнила задание, но ответ на отправку не дошёл. Сервис не шлёт повторно вслепую: результат приходит сообщением, а без него сервис спросил бы статус (приёмочный тест S-D03-1).",
                    List.of("Карточка оператора: попытка несколько секунд «в процессе», затем закрыта исходом «задание уже завершено»; повторной отправки нет",
                            "Статус задания становится «Выполнено»",
                            "Счётчик исполнений в эмуляторе остаётся равным 1"),
                    faults("loseResponseNext", 1, "loseResponseDelayMs", 0L), true,
                    "Включён сбой «потерять ответ». Откройте карточку задания: результат придёт сообщением, попытка закроется, когда истечёт таймаут ответа."),
            new Scenario("UNAVAILABLE", "Внешняя система недоступна", "D05",
                    "Эмулятор отвечает 503. Сервис не теряет задание и повторяет отправку с растущей паузой.",
                    List.of("Карточка оператора: попытки с растущей паузой между ними",
                            "Баннер состояния интеграции вверху",
                            "Нажмите «Сбросить сбои» в блоке «Для разработчика»: задание уйдёт и выполнится"),
                    faults("unavailable", true), true,
                    "Эмулятор «лежит». Чтобы восстановить связь, нажмите «Сбросить сбои»."),
            new Scenario("DUPLICATE_DELIVERY", "Дубль сообщения с результатом", "D04",
                    "Внешняя система присылает одно и то же сообщение дважды. Применяется только первое, дубль не меняет задание.",
                    List.of("Карточка оператора, входящие сообщения: второе помечено «проигнорировано: дубль»",
                            "Задание «Выполнено», счётчик исполнений равен 1"),
                    faults("duplicateDeliveryNext", 1), true,
                    "Следующее сообщение придёт дважды. Откройте карточку задания и смотрите входящие."),
            new Scenario("DELAYED_RESULT", "Результат приходит с задержкой", "D02",
                    "Внешняя система приняла задание, но результат придёт только секунд через 15. До результата «Выполнено» не показывается.",
                    List.of("Экран инициатора: «Принято внешней системой» и подсказка рядом",
                            "Секунд через 15 статус становится «Выполнено»"),
                    faults("resultDelayMs", RESULT_DELAY_MS), true,
                    "Результат будет секунд через 15. Откройте задание у инициатора: пока там «Принято внешней системой»."),
            new Scenario("REJECTED", "Внешняя система отклонила задание", "D01/D02",
                    "Содержимое отклонено окончательно. Инициатор видит, что нужно его действие, а не «ошибку».",
                    List.of("Задание «Не выполнено — нужно ваше действие»",
                            "Счётчик «Нужно ваше действие» в шапке у инициатора",
                            "Оператор: задание в очереди проблем"),
                    Map.of(), true,
                    "Задание будет отклонено внешней системой. Откройте экран инициатора: появится «Нужно ваше действие»."),
            new Scenario("RESULT_AFTER_MANUAL_CLOSE", "Результат пришёл после ручного закрытия", "D06",
                    "Исполнение займёт две минуты. Оператор закрывает задание вручную, а настоящий результат приходит позже и поднимает флаг расхождения.",
                    List.of("Карточка оператора: закройте задание вручную с причиной",
                            "Статус у инициатора: «Закрыто оператором, не подтверждено»",
                            "Через две минуты: флаг расхождения и результат внешней системы в карточке"),
                    faults("executionDelayMs", EXECUTION_DELAY_MANUAL_CLOSE_MS), true,
                    "Исполнение займёт около двух минут. Закройте задание вручную в карточке, пока оно «Принято»."),
            new Scenario("GARBAGE_MESSAGE", "Нечитаемое сообщение от внешней системы", "D05",
                    "Эмулятор присылает сообщение с верной подписью, но не JSON. Оно не теряется и не ломает приём, а попадает в карантин.",
                    List.of("Экран «Карантин»: новое сообщение с причиной «не разобрать»",
                            "Действия «Обработать заново» и «Разобрано» только у оператора"),
                    Map.of(), false,
                    "Сообщение отправлено. Откройте «Карантин»."),
            new Scenario("MISSING_EXTERNALLY", "Внешняя система «забыла» задание", "D07",
                    "Задание принято, но внешняя система потеряла его. Сверка находит расхождение и предлагает отправить заново.",
                    List.of("Дождитесь статуса «Принято» и нажмите «Забыть» у этого задания",
                            "Экран «Сверка»: запустите сверку",
                            "Строка «Нет во внешней системе», действие «Отправить повторно», затем «Выполнено»"),
                    faults("executionDelayMs", EXECUTION_DELAY_MISSING_MS), true,
                    "Дождитесь «Принято», затем нажмите «Забыть» у задания и запустите сверку."));

    private DemoScenarios() { }

    static List<Scenario> all() {
        return ALL;
    }

    static Optional<Scenario> find(String id) {
        return ALL.stream().filter(s -> s.id().equals(id)).findFirst();
    }

    /**
     * Reference of the scenario task. The rejected scenario does not use the emulator's global «reject next» switch: a
     * submission of any other task at that moment (right after start the seeded ones are still being sent) would take it.
     * The emulator rejects content whose reference starts with {@code REJECT}, so exactly this task is rejected.
     */
    static String reference(Scenario s, String suffix) {
        return (s.id().equals("REJECTED") ? "REJECT-DEMO-" : "DEMO-" + s.id().substring(0, 4) + "-") + suffix;
    }

    /** What every scenario task looks like: valid, below the amount limit, recognisable in the registry. */
    static OperationType taskType() {
        return OperationType.ISSUE_CERTIFICATE;
    }

    static String taskAmount() {
        return "100.00";
    }

    private static Map<String, Object> faults(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put((String) kv[i], kv[i + 1]);
        }
        return Map.copyOf(m);
    }
}
