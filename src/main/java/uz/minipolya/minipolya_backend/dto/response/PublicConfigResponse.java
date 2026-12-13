package uz.minipolya.minipolya_backend.dto.response;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * {@code GET /api/config}: the public switches the Mini App reads before it offers a flow.
 * Nothing per user and no money figure.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PublicConfigResponse {

    /**
     * False: no new card payment or card binding starts — the Mini App hides "pay by card"
     * and "add card"; the server refuses them anyway with 409 {@code CARD_PAYMENTS_DISABLED}.
     */
    private boolean cardPaymentsEnabled;
}
