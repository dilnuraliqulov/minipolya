package uz.minipolya.minipolya_backend.entity;

import org.junit.jupiter.api.Test;
import uz.minipolya.minipolya_backend.entity.OwnerLegalDetails.ContractStatus;
import uz.minipolya.minipolya_backend.entity.OwnerLegalDetails.LegalType;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link OwnerLegalDetails#canReceivePayouts}: a legal form, a tax id valid for it (9 digits;
 * 14 for the self-employed), a signed contract and a recipient id — all four.
 */
class OwnerPayoutReadinessTest {

    private static OwnerLegalDetails details(LegalType type, String tin, ContractStatus contract, String recipient) {
        return OwnerLegalDetails.builder().legalType(type).tin(tin)
                .atmosContractStatus(contract).atmosRecipientId(recipient).build();
    }

    @Test
    void everythingInPlaceCanBePaid() {
        assertThat(details(LegalType.YATT, "123456789", ContractStatus.SIGNED, "11299").canReceivePayouts()).isTrue();
        assertThat(details(LegalType.MCHJ, "301234567", ContractStatus.SIGNED, "11299").canReceivePayouts()).isTrue();
        assertThat(details(LegalType.SELF_EMPLOYED, "31234567890123", ContractStatus.SIGNED, "11299")
                .canReceivePayouts()).isTrue();
    }

    @Test
    void aContractMovedBackToPendingOrNoneCannot() {
        assertThat(details(LegalType.YATT, "123456789", ContractStatus.PENDING, "11299").canReceivePayouts()).isFalse();
        assertThat(details(LegalType.YATT, "123456789", ContractStatus.NONE, "11299").canReceivePayouts()).isFalse();
        assertThat(details(LegalType.YATT, "123456789", ContractStatus.SIGNED, null).canReceivePayouts()).isFalse();
        assertThat(details(LegalType.YATT, "123456789", ContractStatus.SIGNED, " ").canReceivePayouts()).isFalse();
    }

    @Test
    void aMissingLegalFormOrTaxIdCannot() {
        assertThat(details(null, "123456789", ContractStatus.SIGNED, "11299").canReceivePayouts()).isFalse();
        assertThat(details(LegalType.YATT, null, ContractStatus.SIGNED, "11299").canReceivePayouts()).isFalse();
        assertThat(details(LegalType.YATT, "", ContractStatus.SIGNED, "11299").canReceivePayouts()).isFalse();
    }

    @Test
    void theTaxIdMustFitTheLegalForm() {
        assertThat(details(LegalType.YATT, "12345678", ContractStatus.SIGNED, "11299").canReceivePayouts()).isFalse();
        assertThat(details(LegalType.YATT, "12345678a", ContractStatus.SIGNED, "11299").canReceivePayouts()).isFalse();
        assertThat(details(LegalType.MCHJ, "31234567890123", ContractStatus.SIGNED, "11299").canReceivePayouts()).isFalse();
        assertThat(details(LegalType.SELF_EMPLOYED, "123456789", ContractStatus.SIGNED, "11299")
                .canReceivePayouts()).isFalse();
    }
}
