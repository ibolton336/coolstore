package com.redhat.coolstore.service;

import com.enterprise.audit.logging.config.AuditConfiguration;
import com.enterprise.audit.logging.model.AuditEvent;
import com.enterprise.audit.logging.model.AuditResult;
import com.enterprise.audit.logging.service.StreamableAuditLogger;
import com.redhat.coolstore.model.Order;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.persistence.EntityManager;
import jakarta.persistence.criteria.CriteriaBuilder;
import jakarta.persistence.criteria.CriteriaQuery;
import jakarta.persistence.criteria.Root;

@ApplicationScoped
public class OrderService {

  @Inject
  private EntityManager em;

  private StreamableAuditLogger auditLogger;

  @PostConstruct
  public void init() {
    // audit-logging 2.0.0: use StreamableAuditLogger with AuditConfiguration for TCP streaming
    AuditConfiguration config = new AuditConfiguration();
    config.setStreamHost("localhost");
    config.setStreamPort(9000);
    auditLogger = new StreamableAuditLogger(config);
  }

  @PreDestroy
  public void cleanup() {
    if (auditLogger != null) {
      auditLogger.close();
    }
  }

  public void save(Order order) {
    em.persist(order);
    AuditEvent event = new AuditEvent(
        Instant.now(),
        "ORDER_SAVE",
        "system",
        null,
        "coolstore-monolith",
        "OrderService",
        "save",
        String.valueOf(order.getOrderId()),
        AuditResult.SUCCESS,
        "Order saved",
        Map.of(),
        null,
        null,
        null
    );
    auditLogger.logEventAsync(event);
  }

  public List<Order> getOrders() {
    CriteriaBuilder cb = em.getCriteriaBuilder();
    CriteriaQuery<Order> criteria = cb.createQuery(Order.class);
    Root<Order> member = criteria.from(Order.class);
    criteria.select(member);
    return em.createQuery(criteria).getResultList();
  }

  public Order getOrderById(long id) {
    return em.find(Order.class, id);
  }

}
