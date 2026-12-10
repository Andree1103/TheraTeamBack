package com.therateam.therateam.service;

import com.therateam.therateam.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * "Eliminar" en Configuraciones borraba de verdad, y por eso casi nunca funcionaba.
 *
 * Las dieciséis tablas de catálogo están apuntadas por alguna llave foránea que bloquea, así que
 * el DELETE reventaba en cuanto la fila se había usado una vez y en pantalla solo se leía "Error
 * al eliminar". Cuando sí funcionaba —la fila que nunca se usó— la destruía sin vuelta atrás.
 *
 * Lo que de verdad hay que vigilar aquí es la excepción: hay filas cuya clave está escrita en el
 * código ("ANULADA", "PRESENCIAL"), y apagarlas dejaría al sistema buscando un estado que ya no
 * puede elegir. Eso lo impedía la llave foránea por accidente; ahora tiene que impedirlo la regla.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CatalogoBajaLogicaTest {

    @SuppressWarnings("unchecked")
    private <T extends Catalogo> JpaRepository<T, Long> repoCon(T fila, Long id) {
        JpaRepository<T, Long> repo = mock(JpaRepository.class);
        when(repo.findById(id)).thenReturn(Optional.of(fila));
        when(repo.findById(argThat(otro -> !id.equals(otro)))).thenReturn(Optional.empty());
        when(repo.save(any())).thenAnswer(inv -> inv.getArgument(0));
        return repo;
    }

    private TipoTerapia tipoTerapia(String nombre, String key, Boolean activo) {
        TipoTerapia t = new TipoTerapia();
        t.setId(14L); t.setNombre(nombre); t.setKey(key); t.setActivo(activo);
        return t;
    }

    private CatEstadoCita estadoCita(String nombre, String key) {
        CatEstadoCita e = new CatEstadoCita();
        e.setId(9L); e.setNombre(nombre); e.setKey(key); e.setActivo(true);
        return e;
    }

    @Test
    void unTipoDeTerapiaConCitasSeApagaEnVezDeFallar() {
        // Es el caso que se reportó: "LENGUAJE EVA OROFACIAL" tenía citas, y el DELETE chocaba
        // contra la llave foránea de citas.tipo_terapia_id.
        TipoTerapia t = tipoTerapia("LENGUAJE EVA OROFACIAL", "LENGUAJE_EVA", true);
        JpaRepository<TipoTerapia, Long> repo = repoCon(t, 14L);

        assertThat(BajaLogica.darDeBaja(repo, 14L)).isTrue();

        assertThat(t.getActivo()).isFalse();
        verify(repo).save(t);
        verify(repo, never()).deleteById(any());
        verify(repo, never()).delete(any());
    }

    @Test
    void darDeBajaDosVecesNoSeQueja() {
        // La pantalla puede repetir la llamada; el resultado que se pedía ya está.
        TipoTerapia t = tipoTerapia("Terapia Física", "FISICA", false);
        JpaRepository<TipoTerapia, Long> repo = repoCon(t, 14L);

        assertThat(BajaLogica.darDeBaja(repo, 14L)).isTrue();

        verify(repo, never()).save(any());
    }

    @Test
    void unIdQueNoExisteSigueSiendoUn404() {
        JpaRepository<TipoTerapia, Long> repo = repoCon(tipoTerapia("x", "X", true), 14L);

        assertThat(BajaLogica.darDeBaja(repo, 999L)).isFalse();
    }

    @Test
    void unEstadoQueElCodigoBuscaPorClaveNoSePuedeApagar() {
        CatEstadoCita anulada = estadoCita("Anulada", "ANULADA");
        JpaRepository<CatEstadoCita, Long> repo = repoCon(anulada, 9L);

        assertThatThrownBy(() -> BajaLogica.darDeBaja(repo, 9L))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Anulada")
                .hasMessageContaining("funcionamiento del sistema");

        assertThat(anulada.getActivo()).isTrue();
        verify(repo, never()).save(any());
    }

    @Test
    void unEstadoQueNadieNombraEnElCodigoSiSePuedeApagar() {
        CatEstadoCita inventado = estadoCita("En sala de espera", "EN_SALA_DE_ESPERA");
        JpaRepository<CatEstadoCita, Long> repo = repoCon(inventado, 9L);

        assertThat(BajaLogica.darDeBaja(repo, 9L)).isTrue();
        assertThat(inventado.getActivo()).isFalse();
    }

    @Test
    void laClaveProtegidaDeUnCatalogoNoProtegeLaDelOtro() {
        // "PRESENCIAL" es intocable como modalidad. Un tipo de terapia que por casualidad se
        // llamara igual es configuración del negocio y se tiene que poder retirar.
        TipoTerapia t = tipoTerapia("Presencial", "PRESENCIAL", true);
        JpaRepository<TipoTerapia, Long> repo = repoCon(t, 14L);

        assertThat(BajaLogica.darDeBaja(repo, 14L)).isTrue();
        assertThat(t.getActivo()).isFalse();
    }

    @Test
    void unaFilaSinClaveNuncaEsDelSistema() {
        // Monedas, sedes y plantillas de paquete no tienen `key`: son configuración y punto.
        CatMoneda m = new CatMoneda();
        m.setId(1L); m.setNombre("Soles"); m.setActivo(true);
        JpaRepository<CatMoneda, Long> repo = repoCon(m, 1L);

        assertThat(BajaLogica.darDeBaja(repo, 1L)).isTrue();
        assertThat(m.getActivo()).isFalse();
    }
}
