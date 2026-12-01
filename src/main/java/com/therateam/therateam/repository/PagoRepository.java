package com.therateam.therateam.repository;
import com.therateam.therateam.dto.PagoDTO;
import com.therateam.therateam.model.Pago;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
@Repository
public interface PagoRepository extends JpaRepository<Pago, Long> {
    List<Pago> findByTratamientoId(Long tratamientoId);

    /**
     * Cuando se pago por ultima vez cada uno de estos paquetes.
     *
     * Una sola consulta agrupada para toda la pagina, no una por fila: este dato se ensena en
     * un listado y un N+1 aqui se nota.
     *
     * Que cuenta como pago: cualquier cobro del paquete donde el paciente puso algo, sea
     * efectivo o saldo a favor suyo de antes. No cuentan las devoluciones —ahi el dinero sale,
     * y poner su fecha como "ultimo pago" seria justo al reves— ni las ventas de producto. La
     * condicion mira el dinero y no el metodo: un cobro pagado entero con el saldo del paciente
     * tiene trajoDinero en false porque no entro nada en caja ese dia, y aun asi es un pago.
     */
    @Query("""
        SELECT pg.tratamiento.id, MAX(pg.fechaPago)
        FROM Pago pg
        WHERE pg.tratamiento.id IN :tratamientoIds
          AND pg.esDevolucion = false
          AND pg.esAdicional = false
          AND (COALESCE(pg.montoRecibido, 0) > 0
               OR COALESCE(pg.saldoPrevio, 0) - COALESCE(pg.saldoGenerado, 0) > 0)
        GROUP BY pg.tratamiento.id
        """)
    List<Object[]> fechaUltimoPagoPorTratamiento(@Param("tratamientoIds") List<Long> tratamientoIds);
    List<Pago> findByPacienteId(Long pacienteId);
    List<Pago> findByCitaId(Long citaId);

    /** Cuantas filas de aqui cuelgan de este paciente. Se usa antes de borrarlo:
     *  la FK no tiene ON DELETE, asi que una sola basta para que el borrado falle. */
    long countByPacienteId(Long pacienteId);

    /**
     * Ingresos del día agrupados por método de pago — para el cierre de caja. Una devolución
     * (esDevolucion=true) es plata que SALIÓ, así que resta en vez de sumar — de lo contrario
     * una cita anulada con devolución de dinero infla la caja como si fuera un cobro más.
     */
    @Query("""
        SELECT m.id, m.nombre,
               SUM(CASE WHEN pg.esDevolucion = true THEN -pg.montoRecibido ELSE pg.montoRecibido END)
        FROM Pago pg
        LEFT JOIN pg.metodo m
        WHERE pg.fechaPago >= :inicioDia AND pg.fechaPago < :finDia
          AND pg.trajoDinero = true
        GROUP BY m.id, m.nombre
        HAVING SUM(CASE WHEN pg.esDevolucion = true THEN -pg.montoRecibido ELSE pg.montoRecibido END) <> 0
        """)
    List<Object[]> sumMontoPorMetodoEntreFechas(@Param("inicioDia") LocalDateTime inicioDia,
                                                 @Param("finDia") LocalDateTime finDia);

    /**
     * Lo contrario: los pagos del dia con un metodo marcado como "no es dinero en caja".
     *
     * No entran en el arqueo —no hay nada de eso en el cajon— pero tampoco se esconden: el
     * cierre los lista aparte. Si no se vieran, la pregunta "¿y los S/ 5,290 que cobre hoy?"
     * no tendria respuesta en la pantalla donde se hace.
     */
    @Query("""
        SELECT m.id, m.nombre,
               SUM(CASE WHEN pg.esDevolucion = true THEN -pg.montoRecibido ELSE pg.montoRecibido END)
        FROM Pago pg
        LEFT JOIN pg.metodo m
        WHERE pg.fechaPago >= :inicioDia AND pg.fechaPago < :finDia
          AND pg.trajoDinero = false
          AND pg.esDevolucion = false
        GROUP BY m.id, m.nombre
        HAVING SUM(CASE WHEN pg.esDevolucion = true THEN -pg.montoRecibido ELSE pg.montoRecibido END) <> 0
        """)
    List<Object[]> sumFueraDeCajaEntreFechas(@Param("inicioDia") LocalDateTime inicioDia,
                                              @Param("finDia") LocalDateTime finDia);

    /*
     * Los tres conceptos del cierre de caja. Van como consultas separadas y no como un
     * GROUP BY sobre un CASE: la clasificación depende de si el pago tiene líneas de venta,
     * y meter un EXISTS dentro del CASE (y repetirlo en el GROUP BY) es frágil. Las tres son
     * excluyentes y su suma tiene que dar el mismo total que sumMontoPorMetodoEntreFechas.
     *
     * En las tres, una devolución resta en vez de sumar, igual que en el total por método.
     */

    /** Terapias y paquetes: todo cobro que no es "adicional" (incluye los adelantos a cuenta). */
    @Query("""
        SELECT COALESCE(SUM(CASE WHEN pg.esDevolucion = true THEN -pg.montoRecibido ELSE pg.montoRecibido END), 0)
        FROM Pago pg
        WHERE pg.fechaPago >= :inicioDia AND pg.fechaPago < :finDia
          AND pg.trajoDinero = true
          AND pg.esAdicional = false
        """)
    BigDecimal sumTerapiasEntreFechas(@Param("inicioDia") LocalDateTime inicioDia,
                                       @Param("finDia") LocalDateTime finDia);

    /** Productos: el cobro adicional llegó con líneas de venta del catálogo. */
    @Query("""
        SELECT COALESCE(SUM(CASE WHEN pg.esDevolucion = true THEN -pg.montoRecibido ELSE pg.montoRecibido END), 0)
        FROM Pago pg
        WHERE pg.fechaPago >= :inicioDia AND pg.fechaPago < :finDia
          AND pg.trajoDinero = true
          AND EXISTS (SELECT 1 FROM VentaItem vi WHERE vi.pagoId = pg.id)
        """)
    BigDecimal sumProductosEntreFechas(@Param("inicioDia") LocalDateTime inicioDia,
                                        @Param("finDia") LocalDateTime finDia);

    /** Otros cobros: adicionales de concepto libre, sin producto detrás (ej. "copia de informe"). */
    @Query("""
        SELECT COALESCE(SUM(CASE WHEN pg.esDevolucion = true THEN -pg.montoRecibido ELSE pg.montoRecibido END), 0)
        FROM Pago pg
        WHERE pg.fechaPago >= :inicioDia AND pg.fechaPago < :finDia
          AND pg.trajoDinero = true
          AND pg.esAdicional = true
          AND NOT EXISTS (SELECT 1 FROM VentaItem vi WHERE vi.pagoId = pg.id)
        """)
    BigDecimal sumOtrosCobrosEntreFechas(@Param("inicioDia") LocalDateTime inicioDia,
                                          @Param("finDia") LocalDateTime finDia);

    /**
     * El detalle detras de la fila "Otros cobros": que se cobro aparte, a quien y por cuanto.
     *
     * Mismo criterio que la suma de esa fila —adicional, sin lineas de venta y con un metodo
     * que sea dinero— para que el desglose cuadre contra ella y no contra otra cosa.
     */
    @Query("""
        SELECT new com.therateam.therateam.dto.CobroAdicionalDTO(
            pg.id, pg.fechaPago,
            CONCAT(pac.nombre, ' ', pac.apellido),
            COALESCE(pg.concepto, pg.notas),
            m.nombre,
            CASE WHEN pg.esDevolucion = true THEN -pg.montoRecibido ELSE pg.montoRecibido END)
        FROM Pago pg
        LEFT JOIN pg.paciente pac
        LEFT JOIN pg.metodo m
        WHERE pg.fechaPago >= :inicioDia AND pg.fechaPago < :finDia
          AND pg.trajoDinero = true
          AND pg.esAdicional = true
          AND NOT EXISTS (SELECT 1 FROM VentaItem vi WHERE vi.pagoId = pg.id)
        ORDER BY pg.fechaPago
        """)
    List<com.therateam.therateam.dto.CobroAdicionalDTO> cobrosAdicionalesEntreFechas(
            @Param("inicioDia") LocalDateTime inicioDia, @Param("finDia") LocalDateTime finDia);

    /**
     * Lo cobrado en un rango, y cuantos cobros fueron. Para el Dashboard.
     *
     * Antes la pantalla se traia los pagos y los sumaba en el navegador, pidiendo "los primeros
     * mil". Pasados los mil pagos eso dejo de ser un total y paso a ser un trozo —el mas viejo,
     * ademas—, sin que nada lo dijera. Un total se suma donde estan los datos.
     *
     * Las devoluciones quedan fuera: salieron del cajon, no son ingreso. Contarlas inflaba el
     * mes por el doble de cada devolucion (una vez el cobro, otra la devolucion).
     */
    @Query("""
        SELECT COALESCE(SUM(pg.montoRecibido), 0), COUNT(pg)
        FROM Pago pg
        WHERE pg.fechaPago >= :desde AND pg.fechaPago < :hasta
          AND pg.esDevolucion = false
        """)
    Object[] resumenEntreFechas(@Param("desde") LocalDateTime desde,
                                @Param("hasta") LocalDateTime hasta);

    /**
     * Lo devuelto en el turno. Es dinero que SALIO del cajon, asi que resta del saldo final.
     *
     * Va aparte de los ingresos a proposito. El arqueo del dia es lo que se cobro ese dia y no
     * se mezcla con reintegros de cobros viejos —esa fue la decision del negocio cuando las
     * devoluciones pasaron a tener su propio metodo—, pero eso no las saca del cajon: el dinero
     * se entrego igual, y el cierre tiene que cuadrar contra lo que queda. Antes solo aparecian
     * en el bloque "fuera de caja", mirando sin restar, y el saldo final del turno sobraba por
     * exactamente lo devuelto.
     *
     * El libro ya lo cuenta asi: cada devolucion escribe su CAJA_SALE (ver LibroService). Esto
     * pone el arqueo de acuerdo con el libro, no inventa un criterio nuevo.
     */
    @Query("""
        SELECT COALESCE(SUM(pg.montoRecibido), 0)
        FROM Pago pg
        WHERE pg.fechaPago >= :inicioDia AND pg.fechaPago < :finDia
          AND pg.esDevolucion = true
        """)
    BigDecimal sumDevolucionesEntreFechas(@Param("inicioDia") LocalDateTime inicioDia,
                                           @Param("finDia") LocalDateTime finDia);

    /** El detalle de esa salida: a quien se le devolvio y por que. Mismo criterio que la suma. */
    @Query("""
        SELECT new com.therateam.therateam.dto.CobroAdicionalDTO(
            pg.id, pg.fechaPago,
            CONCAT(pac.nombre, ' ', pac.apellido),
            COALESCE(pg.concepto, pg.notas),
            m.nombre,
            pg.montoRecibido)
        FROM Pago pg
        LEFT JOIN pg.paciente pac
        LEFT JOIN pg.metodo m
        WHERE pg.fechaPago >= :inicioDia AND pg.fechaPago < :finDia
          AND pg.esDevolucion = true
        ORDER BY pg.fechaPago
        """)
    List<com.therateam.therateam.dto.CobroAdicionalDTO> devolucionesEntreFechas(
            @Param("inicioDia") LocalDateTime inicioDia, @Param("finDia") LocalDateTime finDia);

    /**
     * Proyección liviana para listados: evita la cadena EAGER completa de Pago.tratamiento
     * (Terapeuta->Usuario/TipoTerapeuta/Area/especialidades, TipoTerapia->Area, etc.) — pero sí
     * trae terapeuta/tipo/DNI planos, que la tabla de Pagos sí necesita mostrar.
     */
    @Query("""
        SELECT new com.therateam.therateam.dto.PagoDTO(
            pg.id,
            t.id, t.nombre,
            COALESCE(CONCAT(u.nombre, ' ', u.apellido), CONCAT(uc2.nombre, ' ', uc2.apellido)),
            COALESCE(tt.nombre, ttc.nombre),
            p.id, p.nombre, p.apellido, p.dni,
            m.id, m.nombre,
            pg.montoRecibido, pg.montoAplicado, pg.saldoGenerado, pg.saldoPrevio,
            pg.referencia, pg.notas, pg.fechaPago, pg.createdAt,
            pg.concepto, pg.esAdicional, pg.esDevolucion,
            (SELECT CONCAT(uc.nombre, ' ', uc.apellido) FROM Usuario uc WHERE uc.id = pg.usuarioCreacionId),
            cc.id, cc.fechaInicio
        )
        FROM Pago pg
        LEFT JOIN pg.tratamiento t
        LEFT JOIN t.terapeuta ter
        LEFT JOIN ter.usuario u
        LEFT JOIN t.tipoTerapia tt
        LEFT JOIN pg.paciente p
        LEFT JOIN pg.cita cc
        LEFT JOIN cc.terapeuta terc
        LEFT JOIN terc.usuario uc2
        LEFT JOIN cc.tipoTerapia ttc
        LEFT JOIN pg.metodo m
        ORDER BY pg.fechaPago DESC
        """)
    List<PagoDTO> findAllProjected();

    /**
     * `paciente`, `referencia`, `metodoId`, `tienePaquete`, `montoMin/Max`, `fechaInicio/Fin` nulos = sin restringir por ese filtro.
     * `tienePaquete`: true = solo pagos ligados a un paquete, false = solo pagos sin paquete (cita suelta).
     */
    @Query("""
        SELECT new com.therateam.therateam.dto.PagoDTO(
            pg.id,
            t.id, t.nombre,
            COALESCE(CONCAT(u.nombre, ' ', u.apellido), CONCAT(uc2.nombre, ' ', uc2.apellido)),
            COALESCE(tt.nombre, ttc.nombre),
            p.id, p.nombre, p.apellido, p.dni,
            m.id, m.nombre,
            pg.montoRecibido, pg.montoAplicado, pg.saldoGenerado, pg.saldoPrevio,
            pg.referencia, pg.notas, pg.fechaPago, pg.createdAt,
            pg.concepto, pg.esAdicional, pg.esDevolucion,
            (SELECT CONCAT(uc.nombre, ' ', uc.apellido) FROM Usuario uc WHERE uc.id = pg.usuarioCreacionId),
            cc.id, cc.fechaInicio
        )
        FROM Pago pg
        LEFT JOIN pg.tratamiento t
        LEFT JOIN t.terapeuta ter
        LEFT JOIN ter.usuario u
        LEFT JOIN t.tipoTerapia tt
        LEFT JOIN pg.paciente p
        LEFT JOIN pg.cita cc
        LEFT JOIN cc.terapeuta terc
        LEFT JOIN terc.usuario uc2
        LEFT JOIN cc.tipoTerapia ttc
        LEFT JOIN pg.metodo m
        WHERE (CAST(:paciente AS string) IS NULL
               OR LOWER(CONCAT(p.nombre, ' ', p.apellido)) LIKE LOWER(CONCAT('%', CAST(:paciente AS string), '%')))
          AND (CAST(:referencia AS string) IS NULL OR LOWER(pg.referencia) LIKE LOWER(CONCAT('%', CAST(:referencia AS string), '%')))
          AND (CAST(:metodoId AS long) IS NULL OR m.id = :metodoId)
          AND (CAST(:tienePaquete AS boolean) IS NULL
               OR (:tienePaquete = TRUE AND t.id IS NOT NULL)
               OR (:tienePaquete = FALSE AND t.id IS NULL))
          AND (CAST(:montoMin AS big_decimal) IS NULL OR pg.montoRecibido >= :montoMin)
          AND (CAST(:montoMax AS big_decimal) IS NULL OR pg.montoRecibido <= :montoMax)
          AND (CAST(:fechaInicio AS timestamp) IS NULL OR pg.fechaPago >= :fechaInicio)
          AND (CAST(:fechaFin AS timestamp) IS NULL OR pg.fechaPago <= :fechaFin)
        """)
    Page<PagoDTO> buscarPaged(@Param("paciente") String paciente,
                               @Param("referencia") String referencia,
                               @Param("metodoId") Long metodoId,
                               @Param("tienePaquete") Boolean tienePaquete,
                               @Param("montoMin") BigDecimal montoMin,
                               @Param("montoMax") BigDecimal montoMax,
                               @Param("fechaInicio") LocalDateTime fechaInicio,
                               @Param("fechaFin") LocalDateTime fechaFin,
                               Pageable pageable);

    @Query("""
        SELECT new com.therateam.therateam.dto.PagoDTO(
            pg.id,
            t.id, t.nombre,
            COALESCE(CONCAT(u.nombre, ' ', u.apellido), CONCAT(uc2.nombre, ' ', uc2.apellido)),
            COALESCE(tt.nombre, ttc.nombre),
            p.id, p.nombre, p.apellido, p.dni,
            m.id, m.nombre,
            pg.montoRecibido, pg.montoAplicado, pg.saldoGenerado, pg.saldoPrevio,
            pg.referencia, pg.notas, pg.fechaPago, pg.createdAt,
            pg.concepto, pg.esAdicional, pg.esDevolucion,
            (SELECT CONCAT(uc.nombre, ' ', uc.apellido) FROM Usuario uc WHERE uc.id = pg.usuarioCreacionId),
            cc.id, cc.fechaInicio
        )
        FROM Pago pg
        LEFT JOIN pg.tratamiento t
        LEFT JOIN t.terapeuta ter
        LEFT JOIN ter.usuario u
        LEFT JOIN t.tipoTerapia tt
        LEFT JOIN pg.paciente p
        LEFT JOIN pg.cita cc
        LEFT JOIN cc.terapeuta terc
        LEFT JOIN terc.usuario uc2
        LEFT JOIN cc.tipoTerapia ttc
        LEFT JOIN pg.metodo m
        WHERE p.id = :pacienteId
        ORDER BY pg.fechaPago DESC
        """)
    List<PagoDTO> findByPacienteIdProjected(@Param("pacienteId") Long pacienteId);

    @Query("""
        SELECT new com.therateam.therateam.dto.PagoDTO(
            pg.id,
            t.id, t.nombre,
            COALESCE(CONCAT(u.nombre, ' ', u.apellido), CONCAT(uc2.nombre, ' ', uc2.apellido)),
            COALESCE(tt.nombre, ttc.nombre),
            p.id, p.nombre, p.apellido, p.dni,
            m.id, m.nombre,
            pg.montoRecibido, pg.montoAplicado, pg.saldoGenerado, pg.saldoPrevio,
            pg.referencia, pg.notas, pg.fechaPago, pg.createdAt,
            pg.concepto, pg.esAdicional, pg.esDevolucion,
            (SELECT CONCAT(uc.nombre, ' ', uc.apellido) FROM Usuario uc WHERE uc.id = pg.usuarioCreacionId),
            cc.id, cc.fechaInicio
        )
        FROM Pago pg
        LEFT JOIN pg.tratamiento t
        LEFT JOIN t.terapeuta ter
        LEFT JOIN ter.usuario u
        LEFT JOIN t.tipoTerapia tt
        LEFT JOIN pg.paciente p
        LEFT JOIN pg.cita cc
        LEFT JOIN cc.terapeuta terc
        LEFT JOIN terc.usuario uc2
        LEFT JOIN cc.tipoTerapia ttc
        LEFT JOIN pg.metodo m
        WHERE t.id = :tratamientoId
        ORDER BY pg.fechaPago DESC
        """)
    List<PagoDTO> findByTratamientoIdProjected(@Param("tratamientoId") Long tratamientoId);
}
