package uz.minipolya.minipolya_backend.dto.request;

import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/** {@code PUT /api/admin/settings/card-payments}: turns the card-payment kill switch on or off. */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SetCardPaymentsRequest {

    @NotNull
    private Boolean enabled;
}
