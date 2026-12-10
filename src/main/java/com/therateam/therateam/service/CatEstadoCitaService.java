package com.therateam.therateam.service;

import com.therateam.therateam.model.CatEstadoCita;
import com.therateam.therateam.repository.CatEstadoCitaRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class CatEstadoCitaService {

    private final CatEstadoCitaRepository repository;

    public List<CatEstadoCita> findAll() { return repository.findAll(); }

    /** Los que se pueden elegir hoy. Los retirados siguen en la tabla por las FKs que los apuntan. */
    public List<CatEstadoCita> findActivos() {
        return repository.findAll().stream()
                .filter(e -> !Boolean.FALSE.equals(e.getActivo()))
                .toList();
    }

    public Optional<CatEstadoCita> findById(Long id) { return repository.findById(id); }

    public CatEstadoCita save(CatEstadoCita estado) { return repository.save(estado); }

    public Optional<CatEstadoCita> update(Long id, CatEstadoCita data) {
        return repository.findById(id).map(existing -> {
            existing.setKey(data.getKey());
            existing.setNombre(data.getNombre());
            existing.setColorHex(data.getColorHex());
            existing.setActivo(data.getActivo());
            return repository.save(existing);
        });
    }

    /**
     * "Eliminar" desde Configuraciones da de baja, no borra. El porque esta en {@link BajaLogica}.
     */
    public boolean darDeBaja(Long id) {
        return BajaLogica.darDeBaja(repository, id);
    }
}
