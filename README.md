# jConcurrencyOrchestra

[![CircleCI](https://circleci.com/gh/mn-io/jConcurrencyOrchestra.svg?style=svg)](https://circleci.com/gh/mn-io/jConcurrencyOrchestra)
[![](https://jitpack.io/v/mn-io/jConcurrencyOrchestra.svg)](https://jitpack.io/#mn-io/jConcurrencyOrchestra)

Allows concurrency testing to verify how your program behaves on (triggered) race conditions.


## Get started

Code is the best documentation and therefore start at the given unit tests in 
[OrchestratedInterruptServiceImplTest.java](https://github.com/mn-io/jConcurrencyOrchestra/blob/main/src/test/java/net/mnio/jConcurrencyOrchestra/test/OrchestratedInterruptServiceImplTest.java)

A more realistic use case can be seen in my [spring boot setup repository](https://github.com/mn-io/spring-booter/#Concurrency).
[UserControllerConcurrencyTest.java](https://github.com/mn-io/spring-booter/blob/main/src/test/java/net/mnio/springbooter/controller/UserControllerConcurrencyTest.java)
shows how InterruptService is used within spring environment.


### Usage

```java
final OrchestratedInterruptServiceImpl service = new OrchestratedInterruptServiceImpl(Duration.ofSeconds(10));

final Task update = () -> userService.update(user);  // calls service.interrupt("before-save")
final Task delete = () -> userService.delete(user);

service.startOrFail(
        until(update, "before-save"), // pause just before saving
        finish(delete),               // run completely in the meantime
        finish(update));              // continue
```

| Step                      | Runs the task until                   |
| ------------------------- | ------------------------------------- |
| `until(task, "name")`     | the interruption with this description |
| `next(task)` or `task`    | the next interruption                 |
| `finish(task)`            | its end                               |
| `untilBlocked(task)`      | it waits for another task             |

`startOrFail()` throws an exception if a task fails, `start()` returns false instead.

The interruption does not need to be part of production code, a test can wrap a dependency instead, see the spring boot repository above.


### Waiting for locks

`untilBlocked()` verifies that a task has to wait, e.g. for a (database) lock held by a paused task:

```java
service.startOrFail(
        until(task1, "locked"), // holds the lock
        untilBlocked(task2),    // has to wait for it, fails if it does not
        finish(task1),          // releases the lock, task2 continues on its own
        finish(task2));
```

A task counts as blocked if it neither interrupts nor ends within 200 milliseconds, see `untilBlocked(task, duration)` to change it.
A slow task looks the same. Once the lock is released, both tasks might run at the same time until `task1` interrupts or ends.


### Virtual threads

Tasks run in platform threads by default. Pass a thread factory to use virtual threads (Java 21+), e.g. if your application does:

```java
new OrchestratedInterruptServiceImpl(Duration.ofSeconds(10), Thread.ofVirtual().factory());
```

A `TaskWrapper` is a thread itself and therefore always a platform thread.


## Understanding

Code and tests including comments and output is desired to be self explaining. __Please contact me__ or __create a pull request__ in case anything is not clear or can be improved.

### Demo Service

First understand what our demo service in [MyService.java](https://github.com/mn-io/jConcurrencyOrchestra/blob/main/src/test/java/net/mnio/jConcurrencyOrchestra/test/MyService.java)
is desired to do.

1. Prints and appends to results: **CurrentThreadName**-Task-**TaskName** => 1
2. Interrupts with description: 1 -> 2
3. Prints and appends to results: **CurrentThreadName**-Task-**TaskName** => 2
4. Interrupts with description: 2 -> 3
5. Prints and appends to results: **CurrentThreadName**-Task-**TaskName** => 3

**NB**: Each task is actually a thread. Therefore each task belongs to a single thread. Log will print the thread name as well, which verifies correct behavior.


### What is expected

Our first unit test (`happyPathJava7`) in 
[OrchestratedInterruptServiceImplTest](https://github.com/mn-io/jConcurrencyOrchestra/blob/main/src/test/java/net/mnio/jConcurrencyOrchestra/test/OrchestratedInterruptServiceImplTest.java)
creates two tasks, which run the same service in parallel. 


The member `result` in 
[MyService.java](https://github.com/mn-io/jConcurrencyOrchestra/blob/main/src/test/java/net/mnio/jConcurrencyOrchestra/test/MyService.java) 
is shared between different threads. Normally we could not guarantee a certain order of results collected. 
But as we interrupt after each step and let only one thread work at a time, we can control what happens.


Our simple demo test case has its running order: Task1, Task1, Task2.


### Test Output

The mentioned unit tests logs following output, which explains best what is going on.


#### Before run

First line shows in which running order the tasks will be executed. 
If you don't provide a task name like `/1` it will use a random one.
Each task is actually a thread, therefore thread count increases, here starting with 0.

`[main] INFO TaskSchedule - Running order: Thread-0-Task-/1, Thread-0-Task-/1, Thread-1-Task-/2`


### Task 1 starts first time

Our demo service starts working normally by first given task...

`[Thread-0-Task-/1] INFO MyService - Thread-0-Task-/1 => 1`


... until it is interrupted first time by `interruptService.interrupt(""1->2")`.
A given description like `'1->2'`in code and output can help to understand what is the current state

`[Thread-0-Task-/1] INFO OrchestratedInterruptServiceImpl - 1. time for thread - Interruption '1->2' called`


#### Task 1 starts second time

As seen in running order Task1 can continue from first interruption ...

`[Thread-0-Task-/1] INFO OrchestratedInterruptServiceImpl - 1. time for thread - Continue from interruption '1->2'`

`[Thread-0-Task-/1] INFO MyService - Thread-0-Task-/1 => 2`


... until second interruption is called.

`[Thread-0-Task-/1] INFO OrchestratedInterruptServiceImpl - 2. time for thread - Interruption '2->3' called`


#### Task 2 starts first time

Task2 can start working now ... 

`[Thread-1-Task-/2] INFO MyService - Thread-1-Task-/2 => 1`

`[Thread-1-Task-/2] INFO OrchestratedInterruptServiceImpl - 1. time for thread - Interruption 1->2' called`


#### Tasks finishes by initial running order

... until interrupted and Task1 can continue from second interruption.

`[Thread-0-Task-/1] INFO OrchestratedInterruptServiceImpl - 2. time for thread - Continue from '2->3' interruption`

`[Thread-0-Task-/1] INFO MyService - Thread-0-Task-/1 => 3`


As Task1  has finished, Task2 con continue ....

`[Thread-1-Task-/2] INFO OrchestratedInterruptServiceImpl - 1. time for thread - Continue from 1->2' interruption`

`[Thread-1-Task-/2] INFO MyService - Thread-1-Task-/2 => 2`

`[Thread-1-Task-/2] INFO OrchestratedInterruptServiceImpl - 2. time for thread - Interruption '2->3' called`


... which means each interruption is continues immediately. 

`[Thread-1-Task-/2] INFO OrchestratedInterruptServiceImpl - 2. time for thread - Continue from interruption '2->3'`

`[Thread-1-Task-/2] INFO MyService - Thread-1-Task-/2 => 3`


### Exceptions 

Exceptions can occur and shall not interfere our tests. They are logged and can be verified after completion.
`OrchestratedInterruptServiceImpl.start()` returns a boolean, which gives a quick hint whether everything was OK.
`startOrFail()` throws an `OrchestrationException` with the original exception as cause instead.


### Failures

`start()` and `startOrFail()` throw an `OrchestrationException` if tasks cannot run as defined:

- a task does not complete its step in time (30 seconds by default), e.g. because it interrupts endlessly or needs a lock which is held by a paused task
- a task is expected to be blocked but it is not
- a task has already ended but is in running order again, or it ends without reaching its checkpoint
- `interrupt()` is called by a thread which is not a task, e.g. by asynchronous code
- a `TaskWrapper` is started twice, or `start()` is called while it is already running

Remaining tasks are aborted then: `interrupt()` throws an exception, so that they can clean up one by one, e.g. roll back.


### Limitations

Switching between tasks also synchronizes their memory. Therefore a missing `volatile` cannot be found, see jcstress below.


## Comparison

This library replays exactly the order you define. Most other tools search for a failing order themselves.

| Tool                                                | Finds unknown races | Same result every run | Needs interruptions | Setup                  | Use it for                                                  |
| --------------------------------------------------- | ------------------- | --------------------- | ------------------- | ---------------------- | ----------------------------------------------------------- |
| jConcurrencyOrchestra                               | no                  | yes                   | yes                 | test dependency        | a specific race, also with Spring and a database            |
| [Lincheck](https://github.com/JetBrains/lincheck)   | yes                 | yes                   | no                  | test dependency        | in-memory code and data structures, prints the failing order |
| [VMLens](https://vmlens.com/)                       | yes                 | yes                   | no                  | Maven plugin           | in-memory code in plain JUnit tests                         |
| [Fray](https://github.com/cmu-pasta/fray)           | yes                 | by replay             | no                  | Maven or Gradle plugin | randomized search, also for deadlocks, downloads its own JDK |
| [jcstress](https://github.com/openjdk/jcstress)     | yes, low level      | no, statistical       | no                  | separate project       | `volatile`, lock-free code, memory model                    |

They complement each other: find a race with one of them, then keep this exact order as a readable regression test with jConcurrencyOrchestra.


### Same race in each tool

Two threads increase a number, but reading and writing it is not atomic. Therefore one update can get lost.

```java
Map<String, Integer> m = new ConcurrentHashMap<>(Map.of("n", 0));
Runnable inc = () -> m.put("n", m.get("n") + 1);
```

**jConcurrencyOrchestra** runs the defined order:

```java
Task a = () -> { int n = m.get("n"); orchestra.interrupt("before-write"); m.put("n", n + 1); };
Task b = inc::run;

orchestra.start(until(a, "before-write"), finish(b), finish(a));
assertEquals(2, m.get("n")); // always fails, it is 1
```

**Lincheck** searches for a failing order:

```java
Lincheck.runConcurrentTest(() -> {
    // create m and inc here
    var a = new Thread(inc);
    var b = new Thread(inc);
    a.start();
    b.start();
    try {
        a.join();
        b.join();
    } catch (InterruptedException e) {
        throw new RuntimeException(e);
    }
    assertEquals(2, m.get("n"));
});
```

**VMLens** repeats the test for the possible orders:

```java
try (var orders = new AllInterleavings("lost update")) {
    while (orders.hasNext()) {
        // create m and inc, start and join both threads, assert as above
    }
}
```

**Fray** repeats the test with random orders:

```java
@ExtendWith(FrayTestExtension.class)
class CounterTest {

    @FrayTest(iterations = 1000)
    void lostUpdate() throws Exception {
        // create m and inc, start and join both threads, assert as above
    }
}
```

**jcstress** runs it millions of times and counts the results:

```java
@JCStressTest
@State
@Outcome(id = "2", expect = Expect.ACCEPTABLE)
@Outcome(id = "1", expect = Expect.FORBIDDEN, desc = "lost update")
public class CounterStress {

    int n;

    @Actor
    public void a() { n++; }

    @Actor
    public void b() { n++; }

    @Arbiter
    public void result(I_Result r) { r.r1 = n; }
}
```
