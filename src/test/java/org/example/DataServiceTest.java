package org.example;

import org.example.api.DataService;
import org.example.cache.CachePolicies;
import org.example.cache.CachingDataServiceDecorator;
import org.example.core.InMemoryDataService;
import org.example.decorator.LoggingDataServiceDecorator;
import org.example.decorator.MetricsDataServiceDecorator;
import org.example.decorator.ValidationDataServiceDecorator;
import org.example.event.DataEvent;
import org.example.event.DataOperation;
import org.example.event.DataServiceListener;
import org.example.event.ObservableDataServiceDecorator;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

@DisplayName("DataService: обязательные тесты")
class DataServiceTest {

    private static class CountingDataService implements DataService {
        int findCount, saveCount, deleteCount;
        Optional<String> nextFindResult = Optional.empty();
        boolean nextDeleteResult = true;
        RuntimeException toThrow;

        @Override
        public Optional<String> findDataByKey(String key) {
            findCount++;
            if (toThrow != null) throw toThrow;
            return nextFindResult;
        }

        @Override
        public void saveData(String key, String data) {
            saveCount++;
            if (toThrow != null) throw toThrow;
        }

        @Override
        public boolean deleteData(String key) {
            deleteCount++;
            if (toThrow != null) throw toThrow;
            return nextDeleteResult;
        }
    }

    private static final class FakeClock {
        private final long[] values;
        private int idx = 0;

        FakeClock(long... values) { this.values = values; }

        long next() { return values[idx++]; }
    }

    @Test
    @DisplayName("базовый сервис: save/find/replace/delete и Optional.empty()")
    void inMemoryCrudAndMissingKey() {
        InMemoryDataService s = new InMemoryDataService();

        Assertions.assertTrue(s.findDataByKey("absent").isEmpty());

        s.saveData("k", "v1");
        Assertions.assertEquals(Optional.of("v1"), s.findDataByKey("k"));

        s.saveData("k", "v2");
        Assertions.assertEquals(Optional.of("v2"), s.findDataByKey("k"));

        Assertions.assertTrue(s.deleteData("k"));
        Assertions.assertFalse(s.deleteData("k"));
        Assertions.assertTrue(s.findDataByKey("k").isEmpty());
    }

    @Test
    @DisplayName("null отклоняется базовым сервисом и конструктором декоратора")
    void nullRejectedEverywhere() {
        InMemoryDataService s = new InMemoryDataService();
        Assertions.assertThrows(NullPointerException.class, () -> s.findDataByKey(null));
        Assertions.assertThrows(NullPointerException.class, () -> s.saveData(null, "v"));
        Assertions.assertThrows(NullPointerException.class, () -> s.saveData("k", null));
        Assertions.assertThrows(NullPointerException.class, () -> s.deleteData(null));

        Assertions.assertThrows(NullPointerException.class,
                () -> new ValidationDataServiceDecorator(null));
    }

    @ParameterizedTest(name = "невалидный ключ \"{0}\" отклоняется без вызова делегата")
    @ValueSource(strings = {"", "   ", "\t\n"})
    void invalidKeyRejected(String key) {
        CountingDataService d = new CountingDataService();
        ValidationDataServiceDecorator v = new ValidationDataServiceDecorator(d);

        Assertions.assertThrows(IllegalArgumentException.class, () -> v.findDataByKey(key));
        Assertions.assertThrows(IllegalArgumentException.class, () -> v.saveData(key, "v"));
        Assertions.assertThrows(IllegalArgumentException.class, () -> v.deleteData(key));
        Assertions.assertEquals(0, d.findCount + d.saveCount + d.deleteCount);
    }

    @ParameterizedTest(name = "невалидное значение \"{0}\" отклоняется без вызова делегата")
    @ValueSource(strings = {"", "   ", "\t"})
    void invalidValueRejected(String data) {
        CountingDataService d = new CountingDataService();
        ValidationDataServiceDecorator v = new ValidationDataServiceDecorator(d);

        Assertions.assertThrows(IllegalArgumentException.class, () -> v.saveData("k", data));
        Assertions.assertEquals(0, d.saveCount);
    }

    @Test
    @DisplayName("null key/value отклоняются NullPointerException")
    void validationRejectsNulls() {
        CountingDataService d = new CountingDataService();
        ValidationDataServiceDecorator v = new ValidationDataServiceDecorator(d);

        Assertions.assertThrows(NullPointerException.class, () -> v.findDataByKey(null));
        Assertions.assertThrows(NullPointerException.class, () -> v.saveData(null, "v"));
        Assertions.assertThrows(NullPointerException.class, () -> v.saveData("k", null));
        Assertions.assertThrows(NullPointerException.class, () -> v.deleteData(null));
        Assertions.assertEquals(0, d.findCount + d.saveCount + d.deleteCount);
    }

    @Test
    @DisplayName("граница длины: 1000 допустимо, 1001 отклоняется")
    void lengthBoundary() {
        CountingDataService d = new CountingDataService();
        ValidationDataServiceDecorator v = new ValidationDataServiceDecorator(d);

        v.saveData("k", "a".repeat(1000));
        Assertions.assertEquals(1, d.saveCount);

        Assertions.assertThrows(IllegalArgumentException.class,
                () -> v.saveData("k", "a".repeat(1001)));
        Assertions.assertEquals(1, d.saveCount);
    }

    @Test
    @DisplayName("первый поиск вызывает делегат, второй — из кэша")
    void secondLookupHitsCache() {
        CountingDataService d = new CountingDataService();
        d.nextFindResult = Optional.of("v");
        CachingDataServiceDecorator c = new CachingDataServiceDecorator(
                d, CachePolicies.presentResultsOnly());

        Assertions.assertEquals(Optional.of("v"), c.findDataByKey("k"));
        Assertions.assertEquals(Optional.of("v"), c.findDataByKey("k"));
        Assertions.assertEquals(1, d.findCount);
    }

    @Test
    @DisplayName("presentResultsOnly не кэширует пустой результат, allResults — кэширует")
    void strategiesDifferOnEmptyResults() {
        CountingDataService d1 = new CountingDataService();
        CachingDataServiceDecorator present = new CachingDataServiceDecorator(
                d1, CachePolicies.presentResultsOnly());
        present.findDataByKey("k");
        present.findDataByKey("k");
        Assertions.assertEquals(2, d1.findCount);

        CountingDataService d2 = new CountingDataService();
        CachingDataServiceDecorator all = new CachingDataServiceDecorator(
                d2, CachePolicies.allResults());
        all.findDataByKey("k");
        all.findDataByKey("k");
        Assertions.assertEquals(1, d2.findCount);
    }

    @Test
    @DisplayName("saveData обновляет кэш, deleteData инвалидирует")
    void saveUpdatesAndDeleteInvalidates() {
        InMemoryDataService storage = new InMemoryDataService();
        storage.saveData("k", "old");
        CachingDataServiceDecorator c = new CachingDataServiceDecorator(
                storage, CachePolicies.presentResultsOnly());

        c.findDataByKey("k");            // кэш: old
        c.saveData("k", "new");          // кэш: new
        storage.deleteData("k");         // storage пуст, кэш не тронут
        Assertions.assertEquals(Optional.of("new"), c.findDataByKey("k"));

        Assertions.assertTrue(c.deleteData("k"));
        Assertions.assertTrue(c.findDataByKey("k").isEmpty());
    }

    @Test
    @DisplayName("исключение saveData/deleteData сохраняет предыдущий кэш")
    void exceptionKeepsCache() {
        CountingDataService throwing = new CountingDataService() {
            @Override public void saveData(String key, String data) {
                super.saveData(key, data);
                throw new IllegalStateException("boom");
            }
            @Override public boolean deleteData(String key) {
                super.deleteData(key);
                throw new IllegalStateException("boom");
            }
        };
        throwing.nextFindResult = Optional.of("v");
        CachingDataServiceDecorator c = new CachingDataServiceDecorator(
                throwing, CachePolicies.presentResultsOnly());

        c.findDataByKey("k");            // кэш: v
        Assertions.assertThrows(IllegalStateException.class, () -> c.saveData("k", "x"));
        Assertions.assertEquals(Optional.of("v"), c.findDataByKey("k"));

        Assertions.assertThrows(IllegalStateException.class, () -> c.deleteData("k"));
        Assertions.assertEquals(Optional.of("v"), c.findDataByKey("k"));
    }

    @Test
    @DisplayName("логирование: точные сообщения всех трёх операций")
    void loggingExactMessages() {
        List<String> logs = new ArrayList<>();
        CountingDataService d = new CountingDataService();
        d.nextFindResult = Optional.of("v");
        DataService s = new LoggingDataServiceDecorator(d, logs::add);

        s.findDataByKey("k");
        s.saveData("k", "v");
        s.deleteData("k");

        Assertions.assertEquals(List.of(
                "find key=k found=true",
                "save key=k",
                "delete key=k deleted=true"
        ), logs);
    }

    @Test
    @DisplayName("логирование: при исключении делегата сообщение не отправляется")
    void loggingSilentOnException() {
        List<String> logs = new ArrayList<>();
        CountingDataService d = new CountingDataService();
        d.toThrow = new IllegalStateException("boom");
        DataService s = new LoggingDataServiceDecorator(d, logs::add);

        Assertions.assertThrows(IllegalStateException.class, () -> s.findDataByKey("k"));
        Assertions.assertThrows(IllegalStateException.class, () -> s.saveData("k", "v"));
        Assertions.assertThrows(IllegalStateException.class, () -> s.deleteData("k"));
        Assertions.assertTrue(logs.isEmpty());
    }

    @Test
    @DisplayName("метрика создаётся при успехе: имя операции и длительность")
    void metricOnSuccess() {
        List<String> metrics = new ArrayList<>();
        FakeClock clock = new FakeClock(10L, 42L);       // 42-10 = 32
        CountingDataService d = new CountingDataService();
        d.nextFindResult = Optional.of("v");
        DataService s = new MetricsDataServiceDecorator(
                d, clock::next, (op, ns) -> metrics.add(op + ":" + ns));

        s.findDataByKey("k");
        Assertions.assertEquals(List.of("find:32"), metrics);
    }

    @Test
    @DisplayName("метрика создаётся при исключении; исключение доходит до клиента")
    void metricOnException() {
        List<String> metrics = new ArrayList<>();
        FakeClock clock = new FakeClock(5L, 100L);       // 100-5 = 95
        CountingDataService d = new CountingDataService();
        d.toThrow = new IllegalStateException("boom");
        DataService s = new MetricsDataServiceDecorator(
                d, clock::next, (op, ns) -> metrics.add(op + ":" + ns));

        IllegalStateException ex = Assertions.assertThrows(IllegalStateException.class,
                () -> s.saveData("k", "v"));
        Assertions.assertEquals("boom", ex.getMessage());
        Assertions.assertEquals(List.of("save:95"), metrics);
    }

    @Test
    @DisplayName("подписка, защита от дубликата и отписка")
    void subscribeDuplicateUnsubscribe() {
        ObservableDataServiceDecorator o =
                new ObservableDataServiceDecorator(new InMemoryDataService());
        DataServiceListener l = e -> {};

        Assertions.assertTrue(o.addListener(l));
        Assertions.assertFalse(o.addListener(l));
        Assertions.assertTrue(o.removeListener(l));
        Assertions.assertFalse(o.removeListener(l));
        Assertions.assertThrows(NullPointerException.class, () -> o.addListener(null));
    }

    @Test
    @DisplayName("SAVED и DELETED: корректные поля; find и неуспешный delete событий не создают")
    void eventPayloads() {
        ObservableDataServiceDecorator o =
                new ObservableDataServiceDecorator(new InMemoryDataService());
        List<DataEvent> events = new ArrayList<>();
        o.addListener(events::add);

        o.findDataByKey("absent");
        Assertions.assertFalse(o.deleteData("absent"));
        Assertions.assertTrue(events.isEmpty());

        o.saveData("k", "v");
        Assertions.assertEquals(1, events.size());
        Assertions.assertEquals(DataOperation.SAVED, events.get(0).operation());
        Assertions.assertEquals("k", events.get(0).key());
        Assertions.assertEquals(Optional.of("v"), events.get(0).value());

        Assertions.assertTrue(o.deleteData("k"));
        Assertions.assertEquals(2, events.size());
        Assertions.assertEquals(DataOperation.DELETED, events.get(1).operation());
        Assertions.assertEquals("k", events.get(1).key());
        Assertions.assertEquals(Optional.empty(), events.get(1).value());
    }

    @Test
    @DisplayName("порядок уведомления; изменение подписки в callback безопасно")
    void listenerOrderAndModificationDuringCallback() {
        ObservableDataServiceDecorator o =
                new ObservableDataServiceDecorator(new InMemoryDataService());
        List<String> order = new ArrayList<>();
        o.addListener(e -> order.add("first"));
        o.addListener(e -> order.add("second"));

        DataServiceListener selfRemoving = new DataServiceListener() {
            @Override public void onDataChanged(DataEvent event) {
                o.removeListener(this);
            }
        };
        o.addListener(selfRemoving);

        Assertions.assertDoesNotThrow(() -> o.saveData("k", "v"));
        Assertions.assertEquals(List.of("first", "second"), order);

        Assertions.assertFalse(o.removeListener(selfRemoving));
    }

    private static final class Chain {
        final InMemoryDataService storage = new InMemoryDataService();
        final List<String> logs = new ArrayList<>();
        final List<String> metrics = new ArrayList<>();
        final List<DataEvent> events = new ArrayList<>();
        final ObservableDataServiceDecorator observable;
        final DataService service;

        Chain() {
            DataService cached = new CachingDataServiceDecorator(
                    storage, CachePolicies.presentResultsOnly());
            observable = new ObservableDataServiceDecorator(cached);
            observable.addListener(events::add);

            AtomicLong clock = new AtomicLong();
            DataService logged = new LoggingDataServiceDecorator(
                    new MetricsDataServiceDecorator(
                            observable,
                            clock::incrementAndGet,
                            (op, ns) -> metrics.add(op)),
                    logs::add);
            service = new ValidationDataServiceDecorator(logged);
        }
    }

    @Test
    @DisplayName("валидный save проходит цепочку: 1 лог, 1 метрика, 1 событие")
    void validSaveFlowsThroughChain() {
        Chain c = new Chain();
        c.service.saveData("k", "v");

        Assertions.assertEquals(List.of("save key=k"), c.logs);
        Assertions.assertEquals(List.of("save"), c.metrics);
        Assertions.assertEquals(1, c.events.size());
        Assertions.assertEquals(DataOperation.SAVED, c.events.get(0).operation());
        Assertions.assertEquals(Optional.of("v"), c.events.get(0).value());
    }

    @Test
    @DisplayName("невалидный save отклоняется снаружи: без логов, метрик и событий")
    void invalidSaveBlockedOutsideChain() {
        Chain c = new Chain();
        Assertions.assertThrows(IllegalArgumentException.class,
                () -> c.service.saveData("k", "   "));

        Assertions.assertTrue(c.logs.isEmpty());
        Assertions.assertTrue(c.metrics.isEmpty());
        Assertions.assertTrue(c.events.isEmpty());
    }

    @Test
    @DisplayName("успешное удаление инвалидирует кэш и публикует событие")
    void deleteInvalidatesCacheAndPublishes() {
        Chain c = new Chain();
        c.service.saveData("k", "v");
        c.logs.clear();
        c.metrics.clear();
        c.events.clear();

        Assertions.assertTrue(c.service.deleteData("k"));
        Assertions.assertEquals(1, c.events.size());
        Assertions.assertEquals(DataOperation.DELETED, c.events.get(0).operation());
        Assertions.assertEquals(List.of("delete key=k deleted=true"), c.logs);
        Assertions.assertEquals(List.of("delete"), c.metrics);

        Assertions.assertTrue(c.service.findDataByKey("k").isEmpty());
    }
}