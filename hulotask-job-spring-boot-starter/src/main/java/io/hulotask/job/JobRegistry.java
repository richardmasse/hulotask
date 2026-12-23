package io.hulotask.job;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import java.util.*;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.beans.factory.config.ConfigurableListableBeanFactory;
import org.springframework.core.MethodIntrospector;
import org.springframework.core.annotation.AnnotatedElementUtils;

/** Discovers {@link HulotaskJob} methods on Spring beans once all singletons are created. */
public class JobRegistry implements SmartInitializingSingleton {
    private final ConfigurableListableBeanFactory beans;
    private final ObjectMapper mapper;
    private final Map<String, RegisteredJob> jobs = new LinkedHashMap<>();

    public JobRegistry(ConfigurableListableBeanFactory beans, ObjectMapper mapper) {
        this.beans = beans;
        this.mapper = mapper;
    }

    /** For tests and non-Spring use: registers the {@link HulotaskJob} methods of the given objects. */
    public static JobRegistry of(ObjectMapper mapper, Object... targets) {
        JobRegistry registry = new JobRegistry(null, mapper);
        for (Object target : targets) registry.scan(target, target.getClass());
        return registry;
    }

    @Override
    public void afterSingletonsInstantiated() {
        for (String name : beans.getBeanDefinitionNames()) {
            if (!beans.containsBeanDefinition(name) || beans.getBeanDefinition(name).isAbstract()) continue;
            Class<?> type = beans.getType(name);
            if (type == null) continue;
            Class<?> target = AopUtils.isAopProxy(type) ? AopUtils.getTargetClass(type) : type;
            if (MethodIntrospector.selectMethods(target, (MethodIntrospector.MetadataLookup<HulotaskJob>) m -> AnnotatedElementUtils.findMergedAnnotation(m, HulotaskJob.class)).isEmpty()) continue;
            Object bean = beans.getBean(name);
            scan(bean, AopUtils.getTargetClass(bean));
        }
    }

    private void scan(Object bean, Class<?> type) {
        Map<Method, HulotaskJob> methods = MethodIntrospector.selectMethods(type,
                (MethodIntrospector.MetadataLookup<HulotaskJob>) m -> AnnotatedElementUtils.findMergedAnnotation(m, HulotaskJob.class));
        methods.forEach((method, annotation) -> {
            Method invocable = AopUtils.selectInvocableMethod(method, bean.getClass());
            RegisteredJob job = new RegisteredJob(bean, invocable, annotation, mapper);
            RegisteredJob previous = jobs.putIfAbsent(job.name(), job);
            if (previous != null) throw new IllegalStateException("Duplicate @HulotaskJob id " + job.name() + " on " + method + " and " + previous.method());
        });
    }

    public Optional<RegisteredJob> find(String name) { return Optional.ofNullable(jobs.get(name)); }
    public Collection<RegisteredJob> all() { return Collections.unmodifiableCollection(jobs.values()); }
}
