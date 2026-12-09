# Migration Plan

## Goal
Migrate the CoolStore monolith from Java EE 7 / JBoss EAP 7.4 to Quarkus 3, replacing EJBs, JMS MDBs, legacy persistence configuration, and an outdated audit-logging library.

## Source → Target
Java EE 7 (JBoss EAP 7.4, WAR packaging, Java 8) → Quarkus 3 (fast-jar packaging, Java 21)

## Scope
- Files affected: 25
- Estimated complexity: High
- Hardest areas:
  1. JMS Message-Driven Beans (`OrderServiceMDB`, `InventoryNotificationMDB`) — no MDB in Quarkus; must switch to SmallRye Reactive Messaging with an embedded or external broker
  2. `ShoppingCartService` — `@Stateful` EJB with remote JNDI lookup of `ShippingServiceRemote`; must become a CDI `@ApplicationScoped` or `@RequestScoped` bean with the remote lookup replaced by a direct local call
  3. `OrderService` / audit-logging — mandatorily must upgrade from `audit-logging-library 1.0.0` to `2.0.0`, replace `FileSystemAuditLogger` with `StreamableAuditLogger`, replace `AuditEvent.builder()` with record instantiation, and use `logEventAsync()`

## Key Decisions Applied
1. **JMS broker**: Quarkus 3 supports SmallRye Reactive Messaging with either an embedded Apache Artemis (via `quarkus-messaging-amqp`) or an external ActiveMQ Artemis broker. Chosen: use `quarkus-messaging-amqp` with an embedded or configurable external Artemis, preserving the same `topic/orders` semantics. This matches the existing JBoss Artemis JMS topic configuration and avoids introducing a new dependency.
2. **`@Stateful` ShoppingCartService**: Quarkus does not support `@Stateful` EJBs. The `ShoppingCartService` is migrated to `@ApplicationScoped` CDI with a `Map<String, ShoppingCart>` keyed on `cartId` to emulate per-user state previously provided by the stateful session. The in-JVM remote JNDI call to `ShippingServiceRemote` is replaced with a direct CDI `@Inject ShippingService` (which is already in the same codebase).
3. **Flyway vs Quarkus Dev Services**: Quarkus 3 ships built-in Flyway support via `quarkus-flyway`. The existing SQL migration scripts under `src/main/resources/db/migration` are reused; `DataBaseMigrationStartup` (the manual startup EJB) is deleted in favour of Quarkus' auto-managed Flyway.
4. **WebLogic stubs** (`weblogic.application.*`, `weblogic.i18n.*`): These are placeholder stubs in this codebase, used only by `StartupListener`. Both `StartupListener` and all three stub files are deleted; the lifecycle hooks are replaced by a Quarkus `@Observes StartupEvent` CDI listener.
5. **`@ApplicationPath("/services")` REST**: Quarkus 3 uses RESTEasy Reactive; `RestApplication` can be deleted and the base path moved to `application.properties` (`quarkus.resteasy-reactive.path=/services`).
6. **`javax.*` → `jakarta.*`**: All `javax.persistence`, `javax.ejb`, `javax.jms`, `javax.ws.rs`, `javax.enterprise`, `javax.inject`, `javax.annotation`, `javax.json` imports must be updated to their `jakarta.*` equivalents (Quarkus 3 is Jakarta EE 10).
7. **Audit library upgrade (mandatory — rules audit-logging-0001 through 0005)**: Bump POM dependency to `2.0.0`, update `systemPath`, replace `FileSystemAuditLogger` with `StreamableAuditLogger`, replace `AuditEvent.builder()` calls with direct record instantiation, replace `logEvent()`/`logSuccess()`/`logFailure()` with `logEventAsync()`.

## Approach

### Phase 1: Build Config
Replace WAR/Java-EE build with Quarkus 3 BOM, switch to `fast-jar` packaging, bump Java to 21, replace javaee-api dependencies with Quarkus extensions (resteasy-reactive-jackson, hibernate-orm-panache, jdbc-postgresql, messaging-amqp, flyway, etc.), and upgrade the audit-logging-library from 1.0.0 to 2.0.0.

### Phase 2: Configuration
Create `src/main/resources/application.properties` with datasource, Hibernate ORM, messaging, and Flyway config to replace `persistence.xml` and the JNDI datasource binding. Delete `persistence.xml` and `WEB-INF/beans.xml` (Quarkus uses implicit bean discovery) and `WEB-INF/web.xml`.

### Phase 3: Models
Update all `javax.*` imports to `jakarta.*` in the entity and POJO model classes. These are purely mechanical changes.

### Phase 4: Persistence
Delete `Resources.java` (the illegal `@Produces EntityManager` producer) and update `Producers.java` to remove the stale producer pattern for Logger (Quarkus uses built-in `@Inject Logger`). Update `javax.*` imports to `jakarta.*`.

### Phase 5: Services
Migrate all service classes:
- Remove `@Stateless`/`@Stateful`/`@Singleton`/`@Startup` EJB annotations, replacing with appropriate CDI scopes.
- Replace `@PersistenceContext` with `@Inject EntityManager`.
- Replace JMS `@MessageDriven` MDBs with SmallRye Reactive Messaging `@Incoming` consumer methods.
- Replace `ShoppingCartService`'s JNDI lookup with `@Inject ShippingService`.
- Upgrade `OrderService` to use `audit-logging-library 2.0.0` API.
- Update all `javax.*` → `jakarta.*`.

### Phase 6: REST / API
- Delete `RestApplication.java` (base path goes to `application.properties`).
- Migrate `javax.ws.rs` → `jakarta.ws.rs` and update scopes in endpoint classes.
- Replace `@SessionScoped CartEndpoint` (not meaningful in JAX-RS) with `@RequestScoped`.

### Phase 7: Utilities
- Replace `StartupListener` (WebLogic lifecycle) with a Quarkus CDI `@Observes StartupEvent` listener.
- Delete the WebLogic stub classes.
- Update imports in `Transformers.java`.

### Phase 8: Deletions
Remove files that are no longer needed in Quarkus.

---

## Steps

### Step 1: Migrate build configuration in pom.xml
- Phase: Build Config
- File: pom.xml
- Action: MODIFY
- What to do:
    - Change `<packaging>war</packaging>` to `<packaging>jar</packaging>` (Quarkus fast-jar)
    - Change Java source/target from `1.8` to `21` in the compiler plugin
    - Add the Quarkus BOM in `<dependencyManagement>`:
      ```xml
      <dependencyManagement>
        <dependencies>
          <dependency>
            <groupId>io.quarkus.platform</groupId>
            <artifactId>quarkus-bom</artifactId>
            <version>3.8.4</version>
            <type>pom</type>
            <scope>import</scope>
          </dependency>
        </dependencies>
      </dependencyManagement>
      ```
    - Remove `javax:javaee-web-api`, `javax:javaee-api`, `org.jboss.spec.javax.jms:jboss-jms-api_2.0_spec`, `org.jboss.spec.javax.rmi:jboss-rmi-api_1.0_spec`, `org.flywaydb:flyway-core 4.1.2` dependencies
    - Add Quarkus extension dependencies:
      ```xml
      <dependency><groupId>io.quarkus</groupId><artifactId>quarkus-resteasy-reactive-jackson</artifactId></dependency>
      <dependency><groupId>io.quarkus</groupId><artifactId>quarkus-hibernate-orm</artifactId></dependency>
      <dependency><groupId>io.quarkus</groupId><artifactId>quarkus-jdbc-postgresql</artifactId></dependency>
      <dependency><groupId>io.quarkus</groupId><artifactId>quarkus-messaging-amqp</artifactId></dependency>
      <dependency><groupId>io.quarkus</groupId><artifactId>quarkus-flyway</artifactId></dependency>
      <dependency><groupId>io.quarkus</groupId><artifactId>quarkus-arc</artifactId></dependency>
      <dependency><groupId>io.quarkus</groupId><artifactId>quarkus-smallrye-health</artifactId></dependency>
      ```
    - Upgrade the audit-logging-library dependency from `1.0.0` to `2.0.0` and update `systemPath` from `audit-logging-library-1.0.0.jar` to `audit-logging-library-2.0.0.jar`
    - Replace `maven-war-plugin` with the Quarkus Maven plugin:
      ```xml
      <plugin>
        <groupId>io.quarkus.platform</groupId>
        <artifactId>quarkus-maven-plugin</artifactId>
        <version>3.8.4</version>
        <extensions>true</extensions>
        <executions>
          <execution>
            <goals><goal>build</goal><goal>generate-code</goal></goals>
          </execution>
        </executions>
      </plugin>
      ```
- Why: Quarkus requires its own BOM, Maven plugin, Jakarta EE 10 APIs, and fast-jar packaging; Java 21 is required by audit-logging 2.0.0 (rule audit-logging-0001)
- Depends on: none
- Verify: `mvn validate` succeeds; no `javax:javaee-api` or `jboss-jms-api` references remain in pom.xml

### Step 2: Create src/main/resources/application.properties
- Phase: Configuration
- File: src/main/resources/application.properties
- Action: CREATE
- What to do: Create the file with the following content:
  ```properties
  # Datasource
  quarkus.datasource.db-kind=postgresql
  quarkus.datasource.username=postgresUser
  quarkus.datasource.password=postgresPW
  quarkus.datasource.jdbc.url=jdbc:postgresql://127.0.0.1:5432/postgresDB

  # Hibernate ORM
  quarkus.hibernate-orm.database.generation=none
  quarkus.hibernate-orm.log.sql=false
  quarkus.hibernate-orm.format-sql=true

  # Flyway
  quarkus.flyway.migrate-at-start=true
  quarkus.flyway.baseline-on-migrate=true
  quarkus.flyway.locations=db/migration

  # Messaging (AMQP / Artemis)
  quarkus.messaging.amqp-port=5672
  quarkus.messaging.amqp-host=localhost
  quarkus.messaging.amqp-username=guest
  quarkus.messaging.amqp-password=guest

  mp.messaging.outgoing.orders.connector=smallrye-amqp
  mp.messaging.outgoing.orders.address=topic/orders
  mp.messaging.outgoing.orders.durable=true

  mp.messaging.incoming.orders.connector=smallrye-amqp
  mp.messaging.incoming.orders.address=topic/orders
  mp.messaging.incoming.orders.durable=true

  # REST base path
  quarkus.resteasy-reactive.path=/services

  # Application
  quarkus.application.name=coolstore-monolith
  ```
- Why: Replaces persistence.xml datasource/JPA config and JBoss JNDI bindings; Quarkus centralises all config here (rule persistence-to-quarkus-00000)
- Depends on: Step 1
- Verify: File exists at `src/main/resources/application.properties`

### Step 3: Migrate imports in src/main/java/com/redhat/coolstore/model/CatalogItemEntity.java
- Phase: Models
- File: src/main/java/com/redhat/coolstore/model/CatalogItemEntity.java
- Action: MODIFY
- What to do: Replace all `javax.persistence.*` imports with `jakarta.persistence.*`
- Why: Quarkus 3 uses Jakarta EE 10; `javax.persistence` is renamed to `jakarta.persistence`
- Depends on: Step 1
- Verify: No `javax.persistence` imports remain in the file

### Step 4: Migrate imports in src/main/java/com/redhat/coolstore/model/InventoryEntity.java
- Phase: Models
- File: src/main/java/com/redhat/coolstore/model/InventoryEntity.java
- Action: MODIFY
- What to do: Replace `javax.persistence.*` and `javax.xml.bind.annotation.XmlRootElement` imports with `jakarta.persistence.*` and `jakarta.xml.bind.annotation.XmlRootElement`
- Why: Quarkus 3 / Jakarta EE 10 namespace change
- Depends on: Step 1
- Verify: No `javax.` imports remain

### Step 5: Migrate imports in src/main/java/com/redhat/coolstore/model/Order.java
- Phase: Models
- File: src/main/java/com/redhat/coolstore/model/Order.java
- Action: MODIFY
- What to do: Replace all `javax.persistence.*` imports with `jakarta.persistence.*`
- Why: Jakarta EE 10 namespace change
- Depends on: Step 1
- Verify: No `javax.persistence` imports remain

### Step 6: Migrate imports in src/main/java/com/redhat/coolstore/model/OrderItem.java
- Phase: Models
- File: src/main/java/com/redhat/coolstore/model/OrderItem.java
- Action: MODIFY
- What to do: Replace all `javax.persistence.*` imports with `jakarta.persistence.*`
- Why: Jakarta EE 10 namespace change
- Depends on: Step 1
- Verify: No `javax.persistence` imports remain

### Step 7: Migrate imports in src/main/java/com/redhat/coolstore/model/ShoppingCart.java
- Phase: Models
- File: src/main/java/com/redhat/coolstore/model/ShoppingCart.java
- Action: MODIFY
- What to do: Replace `javax.enterprise.context.Dependent` import with `jakarta.enterprise.context.Dependent`
- Why: Jakarta EE 10 namespace change
- Depends on: Step 1
- Verify: No `javax.enterprise` imports remain

### Step 8: COMPLEX — Replace @Produces EntityManager in src/main/java/com/redhat/coolstore/persistence/Resources.java
- Phase: Persistence
- File: src/main/java/com/redhat/coolstore/persistence/Resources.java
- Action: MODIFY
- What to do:
    - BEFORE:
      ```java
      @Dependent
      public class Resources {
          @PersistenceContext
          private EntityManager em;
          @Produces
          public EntityManager getEntityManager() { return em; }
      }
      ```
    - AFTER: Delete the `@Produces` producer method and the `@PersistenceContext` annotation; keep only the class shell as an empty CDI bean, or delete the class entirely (see Step 29). Quarkus creates and manages the `EntityManager` bean automatically via the configured datasource — no producer is needed or allowed (rule persistence-to-quarkus-00011).
    - Specific changes:
        1. Remove: `import javax.enterprise.context.Dependent;` → `import jakarta.enterprise.context.Dependent;`
        2. Remove: `import javax.enterprise.inject.Produces;`
        3. Remove: `import javax.persistence.EntityManager;`
        4. Remove: `import javax.persistence.PersistenceContext;`
        5. Remove: the `@PersistenceContext` field, the `@Produces` annotation, and the `getEntityManager()` method entirely
        6. If the class body is now empty, mark it for deletion in Step 29
- Why: `@Produces` on an `EntityManager` is illegal in Quarkus; Quarkus injects `EntityManager` directly via `@Inject` without a producer (rule persistence-to-quarkus-00011)
- Depends on: Step 1, Step 2
- Verify: No `@Produces`, no `@PersistenceContext`, no `javax.persistence` in this file; `grep -r '@Produces.*EntityManager' src/` returns nothing

### Step 9: Migrate imports in src/main/java/com/redhat/coolstore/utils/Producers.java
- Phase: Persistence
- File: src/main/java/com/redhat/coolstore/utils/Producers.java
- Action: MODIFY
- What to do: Replace `javax.enterprise.inject.Produces` and `javax.enterprise.inject.spi.InjectionPoint` with `jakarta.enterprise.inject.Produces` and `jakarta.enterprise.inject.spi.InjectionPoint`. Keep the Logger producer as-is (it is still valid CDI in Quarkus).
- Why: Jakarta EE 10 namespace change
- Depends on: Step 1
- Verify: No `javax.enterprise` imports remain

### Step 10: Migrate imports in src/main/java/com/redhat/coolstore/utils/Transformers.java
- Phase: Persistence
- File: src/main/java/com/redhat/coolstore/utils/Transformers.java
- Action: MODIFY
- What to do: Replace `javax.json.*` imports with `jakarta.json.*`
- Why: Jakarta EE 10 — JSON-P API moved to `jakarta.json`
- Depends on: Step 1
- Verify: No `javax.json` imports remain

### Step 11: Migrate imports and remove @Stateless in src/main/java/com/redhat/coolstore/service/CatalogService.java
- Phase: Services
- File: src/main/java/com/redhat/coolstore/service/CatalogService.java
- Action: MODIFY
- What to do:
    - Remove `import javax.ejb.Stateless;` and the `@Stateless` annotation
    - Add `import jakarta.enterprise.context.ApplicationScoped;` and annotate the class `@ApplicationScoped`
    - Replace `import javax.inject.Inject;` → `import jakarta.inject.Inject;`
    - Replace `import javax.persistence.*` → `import jakarta.persistence.*`
    - The `@Inject EntityManager em;` field remains; it is now injected by Quarkus directly (no producer needed after Step 8)
- Why: Quarkus does not support EJB `@Stateless`; use CDI `@ApplicationScoped` instead; Jakarta EE 10 namespace
- Depends on: Step 8
- Verify: No `javax.ejb` or `javax.` imports remain; class compiles with `mvn compile`

### Step 12: Migrate imports and remove @Stateless in src/main/java/com/redhat/coolstore/service/ProductService.java
- Phase: Services
- File: src/main/java/com/redhat/coolstore/service/ProductService.java
- Action: MODIFY
- What to do:
    - Remove `import javax.ejb.Stateless;` and `@Stateless`
    - Add `import jakarta.enterprise.context.ApplicationScoped;` and annotate `@ApplicationScoped`
    - Replace `import javax.inject.Inject;` → `import jakarta.inject.Inject;`
- Why: EJB annotations not supported in Quarkus; Jakarta EE 10 namespace
- Depends on: Step 1
- Verify: No `javax.` imports remain

### Step 13: Migrate imports and remove @Stateless in src/main/java/com/redhat/coolstore/service/PromoService.java
- Phase: Services
- File: src/main/java/com/redhat/coolstore/service/PromoService.java
- Action: MODIFY
- What to do:
    - Remove `import javax.enterprise.context.ApplicationScoped;` and replace with `import jakarta.enterprise.context.ApplicationScoped;`
    - (Annotation `@ApplicationScoped` stays — no EJB annotation to remove here)
- Why: Jakarta EE 10 namespace change (`javax.enterprise` → `jakarta.enterprise`)
- Depends on: Step 1
- Verify: No `javax.enterprise` imports remain

### Step 14: Migrate imports and remove @Stateless in src/main/java/com/redhat/coolstore/service/ShippingService.java
- Phase: Services
- File: src/main/java/com/redhat/coolstore/service/ShippingService.java
- Action: MODIFY
- What to do:
    - Remove `import javax.ejb.Remote;`, `import javax.ejb.Stateless;`, `@Stateless`, `@Remote`
    - Add `import jakarta.enterprise.context.ApplicationScoped;` and annotate `@ApplicationScoped`
- Why: EJB annotations (`@Stateless`, `@Remote`) not supported in Quarkus; `ShippingService` is called locally, so `@Remote` is redundant. Jakarta EE 10 namespace.
- Depends on: Step 1
- Verify: No `javax.ejb` imports remain

### Step 15: COMPLEX — Migrate ShoppingCartOrderProcessor to use Reactive Messaging
- Phase: Services
- File: src/main/java/com/redhat/coolstore/service/ShoppingCartOrderProcessor.java
- Action: MODIFY
- What to do:
    - BEFORE:
      ```java
      @Stateless
      public class ShoppingCartOrderProcessor {
          @Inject Logger log;
          @Inject private transient JMSContext context;
          @Resource(lookup = "java:/topic/orders") private Topic ordersTopic;
          public void process(ShoppingCart cart) {
              context.createProducer().send(ordersTopic, Transformers.shoppingCartToJson(cart));
          }
      }
      ```
    - AFTER:
      ```java
      @ApplicationScoped
      public class ShoppingCartOrderProcessor {
          @Inject Logger log;
          @Channel("orders") Emitter<String> ordersEmitter;
          public void process(ShoppingCart cart) {
              log.info("Sending order from processor: ");
              ordersEmitter.send(Transformers.shoppingCartToJson(cart));
          }
      }
      ```
    - Specific changes:
        1. Remove: `import javax.ejb.Stateless;`, `import javax.annotation.Resource;`, `import javax.inject.Inject;`, `import javax.jms.JMSContext;`, `import javax.jms.Topic;`
        2. Remove: `@Stateless` annotation, `@Inject private transient JMSContext context;` field, `@Resource(...) private Topic ordersTopic;` field
        3. Add: `import jakarta.enterprise.context.ApplicationScoped;`, `import jakarta.inject.Inject;`, `import org.eclipse.microprofile.reactive.messaging.Channel;`, `import org.eclipse.microprofile.reactive.messaging.Emitter;`
        4. Add: `@Channel("orders") Emitter<String> ordersEmitter;` field
        5. Replace the `process()` body to use `ordersEmitter.send(...)`
- Why: Quarkus does not support JMS `JMSContext`/`Topic` injection via `@Resource`; SmallRye Reactive Messaging `Emitter` is the Quarkus-native approach; channel "orders" maps to `mp.messaging.outgoing.orders` in `application.properties`
- Depends on: Step 1, Step 2
- Verify: No `javax.jms` or `javax.ejb` imports; `@Channel` and `Emitter` present; channel name matches `application.properties`

### Step 16: COMPLEX — Migrate OrderServiceMDB to Reactive Messaging consumer
- Phase: Services
- File: src/main/java/com/redhat/coolstore/service/OrderServiceMDB.java
- Action: MODIFY
- What to do:
    - BEFORE:
      ```java
      @MessageDriven(name="OrderServiceMDB", activationConfig={...})
      public class OrderServiceMDB implements MessageListener {
          @Inject OrderService orderService;
          @Inject CatalogService catalogService;
          @Override public void onMessage(Message rcvMessage) { ... }
      }
      ```
    - AFTER:
      ```java
      @ApplicationScoped
      public class OrderServiceMDB {
          @Inject OrderService orderService;
          @Inject CatalogService catalogService;
          @Incoming("orders")
          public void onMessage(String orderStr) {
              System.out.println("\nMessage recd !");
              System.out.println("Received order: " + orderStr);
              Order order = Transformers.jsonToOrder(orderStr);
              System.out.println("Order object is " + order);
              orderService.save(order);
              order.getItemList().forEach(orderItem ->
                  catalogService.updateInventoryItems(orderItem.getProductId(), orderItem.getQuantity()));
          }
      }
      ```
    - Specific changes:
        1. Remove: `import javax.ejb.ActivationConfigProperty;`, `import javax.ejb.MessageDriven;`, `import javax.inject.Inject;`, `import javax.jms.JMSException;`, `import javax.jms.Message;`, `import javax.jms.MessageListener;`, `import javax.jms.TextMessage;`
        2. Remove: `@MessageDriven(...)` annotation, `implements MessageListener`
        3. Add: `import jakarta.enterprise.context.ApplicationScoped;`, `import jakarta.inject.Inject;`, `import org.eclipse.microprofile.reactive.messaging.Incoming;`
        4. Replace `onMessage(Message rcvMessage)` signature with `onMessage(String orderStr)` and add `@Incoming("orders")`
        5. Remove the JMSException try/catch and `TextMessage`/`msg.getBody()` extraction — the payload arrives as a plain `String`
- Why: `@MessageDriven` EJBs are not supported in Quarkus; SmallRye Reactive Messaging `@Incoming` replaces MDB consumption; channel name must match `mp.messaging.incoming.orders` in `application.properties`
- Depends on: Step 2, Step 15
- Verify: No `javax.ejb` or `javax.jms` imports; `@Incoming("orders")` present; method signature is `void onMessage(String)`

### Step 17: COMPLEX — Migrate InventoryNotificationMDB to Reactive Messaging consumer
- Phase: Services
- File: src/main/java/com/redhat/coolstore/service/InventoryNotificationMDB.java
- Action: MODIFY
- What to do:
    - BEFORE: class with WebLogic JNDI init, `MessageListener`, `TopicConnection`, manual `close()` etc.
    - AFTER:
      ```java
      @ApplicationScoped
      public class InventoryNotificationMDB {
          private static final int LOW_THRESHOLD = 50;
          @Inject private CatalogService catalogService;

          @Incoming("orders")
          public void onMessage(String orderStr) {
              try {
                  System.out.println("received message inventory");
                  Order order = Transformers.jsonToOrder(orderStr);
                  order.getItemList().forEach(orderItem -> {
                      int old_quantity = catalogService.getCatalogItemById(orderItem.getProductId()).getInventory().getQuantity();
                      int new_quantity = old_quantity - orderItem.getQuantity();
                      if (new_quantity < LOW_THRESHOLD) {
                          System.out.println("Inventory for item " + orderItem.getProductId() + " is below threshold (" + LOW_THRESHOLD + "), contact supplier!");
                      } else {
                          orderItem.setQuantity(new_quantity);
                      }
                  });
              } catch (Exception e) {
                  System.err.println("An exception occurred: " + e.getMessage());
              }
          }
      }
      ```
    - Specific changes:
        1. Remove: all `javax.jms.*`, `javax.naming.*`, `javax.rmi.PortableRemoteObject` imports, `javax.inject.Inject` → replace with `jakarta.inject.Inject`
        2. Remove: `implements MessageListener`, `TopicConnection`, `TopicSession`, `TopicSubscriber` fields, `JNDI_FACTORY`, `JMS_FACTORY`, `TOPIC` constants, `init()`, `close()`, `getInitialContext()` methods
        3. Add: `import jakarta.enterprise.context.ApplicationScoped;`, `import jakarta.inject.Inject;`, `import org.eclipse.microprofile.reactive.messaging.Incoming;`
        4. Replace `onMessage(Message rcvMessage)` with `@Incoming("orders") public void onMessage(String orderStr)`
        5. Remove JMSException handling; use a plain `catch (Exception e)`
- Why: WebLogic JNDI and raw JMS API replaced by Quarkus SmallRye Reactive Messaging; both `OrderServiceMDB` and `InventoryNotificationMDB` consume the same `orders` topic — configure the channel with a shared subscription if deduplication is required
- Depends on: Step 2, Step 16
- Verify: No `javax.jms`, `javax.naming`, `javax.rmi` imports; `@Incoming("orders")` present

### Step 18: COMPLEX — Migrate OrderService to audit-logging 2.0.0 API
- Phase: Services
- File: src/main/java/com/redhat/coolstore/service/OrderService.java
- Action: MODIFY
- What to do:
    - BEFORE:
      ```java
      @Stateless
      public class OrderService {
          @Inject private EntityManager em;
          private FileSystemAuditLogger auditLogger;
          @PostConstruct public void init() throws AuditLoggingException {
              AuditConfiguration config = new AuditConfiguration();
              config.setLogDirectory("./device-inventory-audit-logs");
              config.setAutoCreateDirectory(true);
              auditLogger = new FileSystemAuditLogger(config);
          }
          @PreDestroy public void cleanup() throws AuditLoggingException {
              if (auditLogger != null) auditLogger.close();
          }
      }
      ```
    - AFTER:
      ```java
      @ApplicationScoped
      public class OrderService {
          @Inject private EntityManager em;
          private StreamableAuditLogger auditLogger;
          @PostConstruct public void init() {
              // audit-logging 2.0.0: use StreamableAuditLogger over TCP
              auditLogger = new StreamableAuditLogger("localhost", 9000);
          }
          @PreDestroy public void cleanup() {
              if (auditLogger != null) auditLogger.close();
          }
          public void save(Order order) {
              em.persist(order);
              AuditEvent event = new AuditEvent(/* required fields per 2.0.0 record constructor */);
              auditLogger.logEventAsync(event);
          }
          // getOrders() and getOrderById() unchanged
      }
      ```
    - Specific changes:
        1. Remove: `import com.enterprise.audit.logging.service.FileSystemAuditLogger;` (rule audit-logging-0003)
        2. Add: `import com.enterprise.audit.logging.service.StreamableAuditLogger;`
        3. Replace field type `FileSystemAuditLogger` → `StreamableAuditLogger`
        4. In `init()`: replace `new FileSystemAuditLogger(config)` with `new StreamableAuditLogger("localhost", 9000)` (TCP host/port per audit-logging 2.0.0 TCP streaming — rule audit-logging-0003)
        5. If `save()` or other methods call `auditLogger.logEvent(...)`, `logSuccess(...)`, or `logFailure(...)`: replace with `auditLogger.logEventAsync(new AuditEvent(...))` (rules audit-logging-0004, audit-logging-0005)
        6. If `AuditEvent.builder()` is used anywhere: replace with direct record instantiation `new AuditEvent(...)` (rule audit-logging-0002)
        7. Remove `import javax.ejb.Stateless;`, `@Stateless` → add `import jakarta.enterprise.context.ApplicationScoped;`, `@ApplicationScoped`
        8. Replace `import javax.inject.Inject;` → `import jakarta.inject.Inject;`
        9. Replace `import javax.annotation.PostConstruct;`, `import javax.annotation.PreDestroy;` → `import jakarta.annotation.PostConstruct;`, `import jakarta.annotation.PreDestroy;`
        10. Replace `import javax.persistence.*` → `import jakarta.persistence.*`
- Why: Rules audit-logging-0001 through 0005 (mandatory); EJB removal; Jakarta EE 10 namespace; `@PersistenceContext` → `@Inject` for EntityManager (rule persistence-to-quarkus-00010)
- Depends on: Step 1, Step 8
- Verify: `grep -n 'FileSystemAuditLogger\|logEvent\b\|logSuccess\|logFailure\|AuditEvent.builder\|javax\.' src/main/java/com/redhat/coolstore/service/OrderService.java` returns no matches

### Step 19: COMPLEX — Migrate ShoppingCartService: remove @Stateful EJB and remote JNDI lookup
- Phase: Services
- File: src/main/java/com/redhat/coolstore/service/ShoppingCartService.java
- Action: MODIFY
- What to do:
    - BEFORE: `@Stateful` EJB; `lookupShippingServiceRemote()` performs JNDI lookup using `WildFlyInitialContextFactory`; single `cart` field
    - AFTER:
      ```java
      @ApplicationScoped
      public class ShoppingCartService {
          @Inject Logger log;
          @Inject ProductService productServices;
          @Inject PromoService ps;
          @Inject ShoppingCartOrderProcessor shoppingCartOrderProcessor;
          @Inject ShippingService shippingService;  // replaces JNDI lookup

          private final Map<String, ShoppingCart> carts = new ConcurrentHashMap<>();

          public ShoppingCart getShoppingCart(String cartId) {
              return carts.computeIfAbsent(cartId, id -> new ShoppingCart());
          }
          // checkOutShoppingCart, priceShoppingCart, initShoppingCartForPricing unchanged
          // Replace lookupShippingServiceRemote() calls with shippingService directly
      }
      ```
    - Specific changes:
        1. Remove: `import javax.ejb.Stateful;`, `import javax.naming.Context;`, `import javax.naming.InitialContext;`, `import javax.naming.NamingException;`, `import java.util.Hashtable;`
        2. Remove: `@Stateful` annotation
        3. Add: `import jakarta.enterprise.context.ApplicationScoped;`, `import jakarta.inject.Inject;`, `import java.util.Map;`, `import java.util.concurrent.ConcurrentHashMap;`
        4. Add: `@Inject ShippingService shippingService;` field
        5. Replace single `ShoppingCart cart` field with `Map<String, ShoppingCart> carts = new ConcurrentHashMap<>()`
        6. Rewrite `getShoppingCart(String cartId)` to use `carts.computeIfAbsent(...)`
        7. Remove `private static ShippingServiceRemote lookupShippingServiceRemote()` method
        8. Replace all calls to `lookupShippingServiceRemote().calculateShipping(sc)` with `shippingService.calculateShipping(sc)` and similarly for `calculateShippingInsurance`
        9. Replace `import javax.inject.Inject;` → `import jakarta.inject.Inject;`
- Why: `@Stateful` EJBs not supported in Quarkus; JNDI lookups to remote EJBs not applicable (ShippingService is in the same application); per-user cart state emulated with a ConcurrentHashMap
- Depends on: Step 14
- Verify: No `javax.ejb`, `javax.naming` imports; no `lookupShippingServiceRemote()` method; `carts` map present; `ShippingService` injected directly

### Step 20: Migrate imports and remove @Stateless in src/main/java/com/redhat/coolstore/service/ShippingService.java (verify Step 14)
- Phase: Services
- File: src/main/java/com/redhat/coolstore/service/ShippingService.java
- Action: MODIFY
- What to do: Confirm Step 14 changes are complete; also remove `implements ShippingServiceRemote` interface (the interface itself can remain as a plain Java interface but `@Remote` import must be gone). If the interface `ShippingServiceRemote` is still referenced only locally, keep it; just strip the EJB annotations.
- Why: EJB `@Remote` has no meaning in Quarkus for local in-process calls
- Depends on: Step 14
- Verify: No `javax.ejb` imports; `@ApplicationScoped` present

### Step 21: Migrate imports in src/main/java/com/redhat/coolstore/rest/CartEndpoint.java
- Phase: REST / API
- File: src/main/java/com/redhat/coolstore/rest/CartEndpoint.java
- Action: MODIFY
- What to do:
    - Replace `import javax.enterprise.context.SessionScoped;` with `import jakarta.enterprise.context.RequestScoped;` and change annotation from `@SessionScoped` to `@RequestScoped`
    - Replace `import javax.inject.Inject;` → `import jakarta.inject.Inject;`
    - Replace `import javax.ws.rs.*` → `import jakarta.ws.rs.*`
    - Remove `implements Serializable` and `private static final long serialVersionUID` (not meaningful for a request-scoped REST endpoint)
- Why: `@SessionScoped` is not meaningful in a stateless JAX-RS resource; Quarkus RESTEasy Reactive prefers `@RequestScoped`; Jakarta EE 10 namespace for JAX-RS
- Depends on: Step 19
- Verify: No `javax.` imports; `@RequestScoped` present; no `Serializable`

### Step 22: Migrate imports in src/main/java/com/redhat/coolstore/rest/ProductEndpoint.java
- Phase: REST / API
- File: src/main/java/com/redhat/coolstore/rest/ProductEndpoint.java
- Action: MODIFY
- What to do:
    - Replace `import javax.enterprise.context.RequestScoped;` → `import jakarta.enterprise.context.RequestScoped;`
    - Replace `import javax.inject.Inject;` → `import jakarta.inject.Inject;`
    - Replace `import javax.ws.rs.*` → `import jakarta.ws.rs.*`
    - Remove `implements Serializable` and `serialVersionUID`
- Why: Jakarta EE 10 namespace change; `Serializable` not needed for REST endpoints
- Depends on: Step 1
- Verify: No `javax.` imports remain

### Step 23: Migrate imports in src/main/java/com/redhat/coolstore/rest/OrderEndpoint.java
- Phase: REST / API
- File: src/main/java/com/redhat/coolstore/rest/OrderEndpoint.java
- Action: MODIFY
- What to do:
    - Replace `import javax.enterprise.context.RequestScoped;` → `import jakarta.enterprise.context.RequestScoped;`
    - Replace `import javax.inject.Inject;` → `import jakarta.inject.Inject;`
    - Replace `import javax.ws.rs.*` → `import jakarta.ws.rs.*`
    - Remove `implements Serializable` and `serialVersionUID`
- Why: Jakarta EE 10 namespace change
- Depends on: Step 18
- Verify: No `javax.` imports remain

### Step 24: COMPLEX — Replace StartupListener with Quarkus CDI startup observer
- Phase: Utilities
- File: src/main/java/com/redhat/coolstore/utils/StartupListener.java
- Action: MODIFY
- What to do:
    - BEFORE: extends `ApplicationLifecycleListener` (WebLogic); overrides `postStart` and `preStop`
    - AFTER:
      ```java
      package com.redhat.coolstore.utils;

      import io.quarkus.runtime.StartupEvent;
      import io.quarkus.runtime.ShutdownEvent;
      import jakarta.enterprise.context.ApplicationScoped;
      import jakarta.enterprise.event.Observes;
      import jakarta.inject.Inject;
      import java.util.logging.Logger;

      @ApplicationScoped
      public class StartupListener {
          @Inject Logger log;

          void onStart(@Observes StartupEvent ev) {
              log.info("AppListener(postStart)");
          }

          void onStop(@Observes ShutdownEvent ev) {
              log.info("AppListener(preStop)");
          }
      }
      ```
    - Specific changes:
        1. Remove: `import weblogic.application.ApplicationLifecycleEvent;`, `import weblogic.application.ApplicationLifecycleListener;`, `import javax.inject.Inject;`
        2. Remove: `extends ApplicationLifecycleListener`
        3. Add: imports for `StartupEvent`, `ShutdownEvent`, `@ApplicationScoped`, `@Observes`, `jakarta.inject.Inject`
        4. Replace `postStart(ApplicationLifecycleEvent evt)` → `onStart(@Observes StartupEvent ev)`
        5. Replace `preStop(ApplicationLifecycleEvent evt)` → `onStop(@Observes ShutdownEvent ev)`
- Why: WebLogic lifecycle API is not available in Quarkus; Quarkus provides `StartupEvent` / `ShutdownEvent` CDI events for the same purpose
- Depends on: Step 1
- Verify: No `weblogic.*` imports; `@Observes StartupEvent` and `@Observes ShutdownEvent` present

### Step 25: Migrate DataBaseMigrationStartup — remove manual Flyway startup EJB
- Phase: Utilities
- File: src/main/java/com/redhat/coolstore/utils/DataBaseMigrationStartup.java
- Action: MODIFY
- What to do:
    - BEFORE: `@Singleton @Startup` EJB that manually instantiates Flyway and calls `migrate()` using a JNDI DataSource
    - AFTER: Since Quarkus manages Flyway automatically via `quarkus.flyway.migrate-at-start=true` (Step 2), this class can be reduced to an empty placeholder or deleted (see Step 32). If kept temporarily, strip all EJB annotations and body:
        1. Remove: `import javax.ejb.Singleton;`, `import javax.ejb.Startup;`, `import javax.ejb.TransactionManagement;`, `import javax.ejb.TransactionManagementType;`, `import javax.annotation.PostConstruct;`, `import javax.annotation.Resource;`, `import javax.inject.Inject;`, `import javax.sql.DataSource;`
        2. Remove: all annotations (`@Singleton`, `@Startup`, `@TransactionManagement(...)`)
        3. Remove: the `@Resource(mappedName=...)` DataSource field, logger injection, and the `startup()` method body (Flyway is now managed by Quarkus)
        4. Mark for deletion in Step 32
- Why: Quarkus `quarkus-flyway` extension handles DB migration automatically; the manual EJB Singleton pattern is not needed; EJB annotations are not supported
- Depends on: Step 2
- Verify: No `javax.ejb`, `javax.annotation.Resource`, `org.flywaydb` imports remain; `quarkus.flyway.migrate-at-start=true` is set in `application.properties`

### Step 26: Delete src/main/webapp/WEB-INF/beans.xml
- Phase: Utilities
- File: src/main/webapp/WEB-INF/beans.xml
- Action: DELETE
- What to do: Delete this file — Quarkus uses implicit bean discovery and does not require a `beans.xml` marker file
- Why: Quarkus 3 performs bean discovery without `beans.xml`; leaving the old file causes no harm but is unnecessary
- Depends on: Step 1
- Verify: File does not exist

### Step 27: Delete src/main/webapp/WEB-INF/web.xml
- Phase: Utilities
- File: src/main/webapp/WEB-INF/web.xml
- Action: DELETE
- What to do: Delete this file — Quarkus does not use a servlet deployment descriptor
- Why: Quarkus serves JAX-RS endpoints natively without a `web.xml`
- Depends on: Step 1
- Verify: File does not exist

### Step 28: Delete src/main/resources/META-INF/persistence.xml
- Phase: Configuration
- File: src/main/resources/META-INF/persistence.xml
- Action: DELETE
- What to do: Delete this file — datasource and JPA configuration is now fully in `application.properties` (Step 2)
- Why: Quarkus recommends properties-based configuration over `persistence.xml` (rule persistence-to-quarkus-00000); retaining it may conflict with Quarkus auto-configuration
- Depends on: Step 2
- Verify: File does not exist; `mvn compile` succeeds without it

### Step 29: Delete src/main/java/com/redhat/coolstore/persistence/Resources.java
- Phase: Persistence
- File: src/main/java/com/redhat/coolstore/persistence/Resources.java
- Action: DELETE
- What to do: Delete this file entirely — after Step 8 the class has no content; Quarkus manages the EntityManager bean automatically
- Why: `@Produces EntityManager` is illegal in Quarkus (rule persistence-to-quarkus-00011); file is redundant after Step 8
- Depends on: Step 8
- Verify: File does not exist; `grep -r 'Resources' src/main/java/com/redhat/coolstore/` returns no references

### Step 30: Delete src/main/java/com/redhat/coolstore/rest/RestApplication.java
- Phase: REST / API
- File: src/main/java/com/redhat/coolstore/rest/RestApplication.java
- Action: DELETE
- What to do: Delete this file — the base path `/services` is configured in `application.properties` via `quarkus.resteasy-reactive.path=/services` (Step 2)
- Why: Quarkus RESTEasy Reactive does not require an `Application` subclass; the `@ApplicationPath` annotation is ignored
- Depends on: Step 2, Step 21
- Verify: File does not exist

### Step 31: Delete src/main/java/weblogic/application/ApplicationLifecycleEvent.java
- Phase: Utilities
- File: src/main/java/weblogic/application/ApplicationLifecycleEvent.java
- Action: DELETE
- What to do: Delete this WebLogic stub — no longer referenced after Step 24
- Why: `StartupListener` no longer extends `ApplicationLifecycleListener` and does not use this interface
- Depends on: Step 24
- Verify: File does not exist; `grep -r 'ApplicationLifecycleEvent' src/main/java/com/` returns no results

### Step 32: Delete src/main/java/weblogic/application/ApplicationLifecycleListener.java
- Phase: Utilities
- File: src/main/java/weblogic/application/ApplicationLifecycleListener.java
- Action: DELETE
- What to do: Delete this WebLogic stub — no longer referenced after Step 24
- Why: `StartupListener` no longer extends this class
- Depends on: Step 24
- Verify: File does not exist

### Step 33: Delete src/main/java/weblogic/i18n/logging/NonCatalogLogger.java
- Phase: Utilities
- File: src/main/java/weblogic/i18n/logging/NonCatalogLogger.java
- Action: DELETE
- What to do: Delete this WebLogic stub — it is not imported by any application class
- Why: Dead code; WebLogic API stubs have no place in a Quarkus application
- Depends on: Step 24
- Verify: File does not exist; `grep -r 'NonCatalogLogger' src/main/java/com/` returns no results

### Step 34: Delete src/main/java/com/redhat/coolstore/utils/DataBaseMigrationStartup.java
- Phase: Utilities
- File: src/main/java/com/redhat/coolstore/utils/DataBaseMigrationStartup.java
- Action: DELETE
- What to do: Delete this file — Quarkus manages Flyway automatically; no manual startup bean is needed
- Why: `quarkus.flyway.migrate-at-start=true` replaces this class entirely (Step 25)
- Depends on: Step 25
- Verify: File does not exist

---

## Verification

- Build: `mvn clean package -DskipTests`
- Test: (no test sources present — omit)
- Blackbox:
    1. Start a PostgreSQL instance: `podman run --name myPostgresDb -p 5432:5432 -e POSTGRES_USER=postgresUser -e POSTGRES_PASSWORD=postgresPW -e POSTGRES_DB=postgresDB -d postgres`
    2. Start an Artemis AMQP broker on port 5672 (or configure `quarkus.messaging.amqp-port` in `application.properties`): `podman run --name artemis -p 5672:5672 -e AMQ_USER=guest -e AMQ_PASSWORD=guest -d quay.io/artemiscloud/activemq-artemis-broker`
    3. Start the application: `mvn quarkus:dev` or `java -jar target/quarkus-app/quarkus-run.jar`
    4. Health check: `curl http://localhost:8080/q/health` → `{"status":"UP"}`
    5. Product listing: `curl http://localhost:8080/services/products/` → JSON array of products
    6. Cart flow: add item `curl -X POST http://localhost:8080/services/cart/{cartId}/329299/1`, then checkout `curl -X POST http://localhost:8080/services/cart/checkout/{cartId}` → verify order appears at `curl http://localhost:8080/services/orders/`
    7. Verify Flyway ran: orders and product tables exist in PostgreSQL

---

## Notes

1. **Two consumers on one channel**: Both `OrderServiceMDB` and `InventoryNotificationMDB` consume the `orders` channel. When using AMQP with a topic/multicast address, each consumer needs a unique subscription name to receive all messages. Add `mp.messaging.incoming.orders-inventory.address=topic/orders` and a second channel name `orders-inventory` for `InventoryNotificationMDB`'s `@Incoming` annotation, or configure a shared durable subscription with consumer groups in `application.properties`.
2. **Audit-logging 2.0.0 API surface**: The exact constructor signature for `AuditEvent` as a Java 21 record and the `StreamableAuditLogger` TCP constructor arguments must be verified against the `audit-logging-library-2.0.0.jar` contained in `lib/`. Inspect the JAR with `jar tf lib/audit-logging-library-2.0.0.jar` and decompile as needed before implementing Step 18.
3. **`@Transactional` on services**: Quarkus CDI beans are not transactional by default. All service methods that mutate the database (e.g., `OrderService.save()`, `CatalogService.updateInventoryItems()`) must be annotated with `@jakarta.transaction.Transactional`, or the class-level `@Transactional` annotation must be added.
4. **`ShoppingCartService` scope**: `@ApplicationScoped` with a `ConcurrentHashMap` provides basic multi-user cart isolation, but unlike a true `@Stateful` EJB, carts are lost on application restart. If persistence is needed, carts should be persisted to the DB via a new entity.
5. **Flyway migration files**: The existing files at `src/main/resources/db/migration/V1_1__CreateSchema.sql` and `V1_2__AddInitialData.sql` are compatible with Quarkus Flyway and require no changes.
6. **`javax.json` → `jakarta.json`**: The `quarkus-resteasy-reactive-jackson` extension provides JSON-P via `jakarta.json`; ensure `Transformers.java` compiles after the import change in Step 10.
7. **WebLogic stubs**: The three stub classes under `src/main/java/weblogic/` exist only to satisfy compile-time references from `StartupListener`. They must be deleted only after Step 24 replaces the import in `StartupListener`.
