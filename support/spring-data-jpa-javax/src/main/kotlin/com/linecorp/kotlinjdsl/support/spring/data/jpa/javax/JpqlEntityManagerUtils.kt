@file:Suppress("SqlSourceToSinkFlow")

package com.linecorp.kotlinjdsl.support.spring.data.jpa.javax

import com.linecorp.kotlinjdsl.querymodel.jpql.JpqlQuery
import com.linecorp.kotlinjdsl.querymodel.jpql.select.SelectQueries
import com.linecorp.kotlinjdsl.querymodel.jpql.select.SelectQuery
import com.linecorp.kotlinjdsl.render.RenderContext
import org.slf4j.LoggerFactory
import org.springframework.data.domain.Sort
import org.springframework.data.jpa.repository.query.QueryEnhancerFactoryAdaptor
import javax.persistence.EntityManager
import javax.persistence.Query
import javax.persistence.TypedQuery
import kotlin.reflect.KClass

internal object JpqlEntityManagerUtils {
    fun <T : Any> createQuery(
        entityManager: EntityManager,
        query: JpqlQuery<*>,
        returnType: KClass<T>,
        context: RenderContext,
    ): TypedQuery<T> {
        val rendered = JpqlRendererHolder.get().render(query, context)

        return createQuery(entityManager, rendered.query, rendered.params, returnType.java)
    }

    /**
     * Creates a [TypedQuery] for a count query with boxed [java.lang.Long] as the return type.
     *
     * This is separated from the general [createQuery] to work around a Hibernate 5 strictness issue:
     * the primitive `long` vs. boxed `java.lang.Long` mismatch is rejected with
     * `Type specified for TypedQuery [long] is incompatible with query return type [class java.lang.Long]`.
     *
     * Hibernate 6 is lenient about this mismatch today, but the same latent issue remains.
     * Applied consistently across all three support modules (spring-data-jpa, spring-data-jpa-javax,
     * spring-data-jpa-boot4) to remain safe when future Hibernate versions tighten type inference.
     *
     * This matches the convention already used by the auto-count path in `createEnhancedQuery`.
     */
    fun createCountQuery(
        entityManager: EntityManager,
        query: JpqlQuery<*>,
        context: RenderContext,
    ): TypedQuery<Long> {
        val rendered = JpqlRendererHolder.get().render(query, context)

        return entityManager.createQuery(rendered.query, Long::class.javaObjectType).apply {
            setParams(this, rendered.params)
        }
    }

    fun <T : Any> createQuery(
        entityManager: EntityManager,
        query: JpqlQuery<*>,
        queryParams: Map<String, Any?>,
        returnType: KClass<T>,
        context: RenderContext,
    ): TypedQuery<T> {
        val rendered = JpqlRendererHolder.get().render(query, queryParams, context)

        return createQuery(entityManager, rendered.query, rendered.params, returnType.java)
    }

    fun createQuery(
        entityManager: EntityManager,
        query: JpqlQuery<*>,
        context: RenderContext,
    ): Query {
        val rendered = JpqlRendererHolder.get().render(query, context)

        return createQuery(entityManager, rendered.query, rendered.params)
    }

    fun createQuery(
        entityManager: EntityManager,
        query: JpqlQuery<*>,
        queryParams: Map<String, Any?>,
        context: RenderContext,
    ): Query {
        val rendered = JpqlRendererHolder.get().render(query, queryParams, context)

        return createQuery(entityManager, rendered.query, rendered.params)
    }

    fun <T : Any> createEnhancedQuery(
        entityManager: EntityManager,
        query: JpqlQuery<*>,
        returnType: KClass<T>,
        sort: Sort,
        context: RenderContext,
    ): EnhancedTypedQuery<T> {
        val rendered = JpqlRendererHolder.get().render(query, context)

        // Creating a QueryEnhancer parses the query, which is costly, so create it only when it is needed
        val queryEnhancer by lazy(LazyThreadSafetyMode.NONE) { QueryEnhancerFactoryAdaptor.forQuery(rendered.query) }

        // An unsorted query does not need to be rewritten
        val sortedQueryString = if (sort.isUnsorted) rendered.query else queryEnhancer.applySorting(sort)

        return EnhancedTypedQuery(
            createQuery(entityManager, sortedQueryString, rendered.params, returnType.java),
        ) {
            // Use JDSL model to create the count query instead of relying on string parsing
            if (query is SelectQuery<*>) {
                val countQuery = SelectQueries.toCountQuery(query)

                val renderedCount = JpqlRendererHolder.get().render(countQuery, rendered.params, context)

                createQuery(
                    entityManager,
                    renderedCount.query,
                    renderedCount.params,
                    Long::class.javaObjectType,
                )
            } else {
                // Fallback for non-select queries using Spring's enhancer
                createQuery(
                    entityManager,
                    queryEnhancer.createCountQueryFor(),
                    rendered.params,
                    Long::class.javaObjectType,
                )
            }
        }
    }

    private fun <T : Any> createQuery(
        entityManager: EntityManager,
        query: String,
        queryParams: Map<String, Any?>,
        returnType: Class<T>,
    ): TypedQuery<T> =
        entityManager.createQuery(query, returnType).apply {
            setParams(this, queryParams)
        }

    private fun createQuery(
        entityManager: EntityManager,
        query: String,
        queryParams: Map<String, Any?>,
    ): Query =
        entityManager.createQuery(query).apply {
            setParams(this, queryParams)
        }

    private fun setParams(
        query: Query,
        params: Map<String, Any?>,
    ) {
        val parameterNameSet = query.parameters.map { it.name }.toHashSet()

        params.forEach { (name, value) ->
            if (parameterNameSet.contains(name)) {
                query.setParameter(name, value)
            } else {
                if (log.isDebugEnabled) {
                    log.debug(
                        "No parameter named '$name' in query " +
                            "with named parameters [${parameterNameSet.joinToString()}], " +
                            "parameter binding skipped",
                    )
                }
            }
        }
    }
}

private val log = LoggerFactory.getLogger(JpqlEntityManagerUtils::class.java)
